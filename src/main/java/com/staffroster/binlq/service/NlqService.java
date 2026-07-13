package com.staffroster.binlq.service;

import com.staffroster.binlq.model.NlqRequest;
import com.staffroster.binlq.model.NlqResponse;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

@Service
public class NlqService {

    private final SemanticLayerService semanticLayerService;
    private final LlmService llmService;
    private final QueryService queryService;

    // client che chiama tool senza che l'llm sia autonomo
    // i.e. no native function-calling di ToolCallbackProvider + ChatClient
    private final McpSyncClient mcpSyncClient;

    private static final Logger log =
            LoggerFactory.getLogger(NlqService.class);

    public NlqService(SemanticLayerService semanticLayerService, LlmService llmService, QueryService queryService, List<McpSyncClient> mcpSyncClients) {
        this.semanticLayerService = semanticLayerService;
        this.llmService = llmService;
        this.queryService = queryService;
        this.mcpSyncClient = mcpSyncClients.getFirst();
    }

    @Value("${llm.max-requests}")
    private int maxRequests;

    @Value("${llm.max-attempts}")
    private int maxAttempts;


    private static final String PROMPT =
            "You are a PostgreSQL expert working on a workforce management database.\n\n" +
                    "Your final goal is to generate a correct and safe PostgreSQL SELECT query " +
                    "from a natural language question.\n\n" +
                    "Before answering, always output one line starting with \"REASONING:\" containing a " +
                    "brief (1-2 sentence) explanation of your reasoning — why you need more information, " +
                    "or why you have enough to generate the SQL. This line always comes first.\n\n" +
                    "Then, on a new line:\n" +
                    "Before generating the SQL, evaluate whether you already have all the information you need:\n" +
                    "- If you DO NOT have enough information (e.g. you do not know which values " +
                    "a column contains), respond ONLY with a line in the format \"INFO: 1[,2,3,..]\", " +
                    "listing the numbers of the exploration register entries you want to consult. " +
                    "You can do this multiple times if needed.\n" +
                    "- If you already have all the information you need, generate the SQL query " +
                    "directly, enclosed between ```sql and ```. Do not include anything else besides " +
                    "the REASONING line and the SQL block.\n\n" +
                    "If this is not the first turn of this request, the information you have " +
                    "already requested in previous turns can be found at the bottom of this prompt.\n\n" +
                    "Rules that ALWAYS apply to the SQL:\n" +
                    "- Generate ONLY SELECT queries. Never INSERT, UPDATE, DELETE, DROP or DDL.\n" +
                    "- Use ONLY the tables and columns documented in the provided schema.\n" +
                    "- For JSONB fields use correct PostgreSQL syntax (->, ->>, @>, jsonb_array_elements).\n" +
                    "- If you believe the database does not contain enough information to answer, signal it via:\n" +
                    "  SELECT 'Insufficient information: [explain why].' AS message;\n\n" +
                    "Database schema:\n%s\n\n" +
                    "Exploration register:\n%s\n\n" +
                    "Question: %s";


    private static final String REQUEST_PROMPT =
            "\n\n Turn %d — requested information: %s" +
                    "\n %s \n\n" +
                    "Output a \"REASONING:\" line first, explaining briefly whether you now have enough " +
                    "information. Then either generate the SQL enclosed between ```sql and ```, or request " +
                    "more entries from the register with \"INFO: ...\".";





    public NlqResponse queryAndRepair(NlqRequest request) throws IOException {
        // String context = semanticLayerService.getContext("ridotto.yaml");
        String context = semanticLayerService.getContext("ddl.txt");
        String explorationRegister = semanticLayerService.getExplorationRegister();

        String fullPrompt = String.format(PROMPT, context, explorationRegister, request.getNlQuery());

        int requests = 0;

        String sql = null;
        String chainOfThought = "";
        Set<String> prevRequests = new HashSet<String>();

        while (requests <= maxRequests) {
            String response = llmService.generate(fullPrompt, request.getNlQuery());
            sql = extractSql(response);

           chainOfThought = chainOfThought + "\n Turn "+ (requests+1) + ":     " + extractCoT(response) + "\n ";

            String retrievedInfo = "";

            // if ha richiesto info non ha generato sql
            if (sql == null) {

                Pattern pattern = Pattern.compile("INFO:\\s*([0-9,\\s]+)", Pattern.CASE_INSENSITIVE);
                Matcher matcher = pattern.matcher(response);

                List<String> requested = List.of();
                if (matcher.find()) {
                    requested = Stream.of(matcher.group(1).split(","))
                            .map(String::trim)
                            .filter(s -> !s.isEmpty())
                            .toList();
                    System.out.println("Requested indexes:" + requested);
                }

                for (String s : requested) {
                    if(prevRequests.contains(s)) {
                        log.warn("LLM requested already provided index");
                    } else {
                        prevRequests.add(s);
                        String info = retrieveInfo(s);
                        retrievedInfo = retrievedInfo + "\n\n" + info;
                    }
                }

                fullPrompt += String.format(REQUEST_PROMPT, requests + 1, requested, retrievedInfo);
                System.out.println(fullPrompt);
                requests++;
            } else break;
        }

        if (sql == null) {
            fullPrompt = fullPrompt + "\n\nYou have reached the maximum number of information requests. " +
                    "Generate the SQL query now using the information you have available, " +
                    "enclosed between ```sql and ```.";
            String response = llmService.generate(fullPrompt, request.getNlQuery());
            sql = extractSql(response);
            chainOfThought = chainOfThought + "Final turn (forced generation):     " + extractCoT(response) + "\n ";
            log.warn("Max number of explorations reached. Forcing SQL generation.");


        }

        // se ha generato l'sql l'abbiamo già estratto
        // e passiamo al ciclo di selfcorrection
        log.info("Generated SQL:\n {}", sql);

        int attempts = 0;
        QueryService.QueryResult queryResults = queryService.execute(sql);

        while (attempts <= maxAttempts) {
            // if no Postgres error
            if (queryResults.error() == null) {
                log.info("Executed query with success. \n Number of returned rows: {}." +
                        " \n Attempts: {}", queryResults.result().size(), attempts + 1);

                return new NlqResponse(request.getNlQuery(), sql, queryResults.result(), null, chainOfThought);
            } else {
                log.info("Error found in executed query: {}", queryResults.error());
                log.info("Self-correcting query...");

                String response = llmService.generateSelfcorrectionSql(fullPrompt, sql, queryResults.error());
                String selfcorrectionSql = extractSql(response);
                chainOfThought = "Self Correction - Turn: "+ (attempts+1) + ":     " + extractCoT(response) + "\n ";

                log.info("Generated new SQL after self-correction:\n {}", selfcorrectionSql);
                queryResults = queryService.execute(selfcorrectionSql);
                attempts++;
                sql = selfcorrectionSql;
            }
        }
        return new NlqResponse(request.getNlQuery(), sql, null,
                "Could not repair query in " + maxAttempts + " attempts.\nLast error: " + queryResults.error(), chainOfThought);

    }


    private String extractSql(String llmResponse){
        Pattern pattern = Pattern.compile( "```sql\\s*(.*?)\\s*```",
                Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
        Matcher matcher = pattern.matcher(llmResponse);

        String sql = null;
        if (matcher.find()){
            sql = matcher.group(1).trim();
            log.debug("Extracted SQL query.");
        } else {log.warn("SQL block not found.");}
        return sql;
    }

    private String extractCoT(String llmResponse){
        Pattern pattern = Pattern.compile("REASONING:\\s*(.*?)(?=\\n(?:INFO:|```sql)|$)",
                Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
        Matcher matcher = pattern.matcher(llmResponse);

        String cot = "";
        if(matcher.find()){
            cot = matcher.group(1).trim();
            log.debug("Extracted CoT.");
        } else {log.warn("CoT block not found.");}
        return cot;
    }


    private String retrieveInfo(String index){
        String tool = switch (index) {
            case "1"  -> "activity_names";
            case "2"  -> "employee_properties_keys";
            case "3"  -> "employee_skills_values";
            case "4"  -> "employee_skills_keys";
            case "5"  -> "employee_positions_values";
            case "6"  -> "employee_positions_keys";
            case "7"  -> "employee_divisions_keys";
            case "8"  -> "employee_external_divisions_keys";
            case "9"  -> "breakdown_causes";
            case "10" -> "justification_causes";
            case "11" -> "division_tags";
            case "12" -> "division_properties_keys";
            default -> null;
        };
        if (tool == null)
            log.warn("LLM requested unknown index.");

        McpSchema.CallToolRequest request = McpSchema.CallToolRequest.builder(tool).arguments(Map.of()).build();
        McpSchema.CallToolResult result = mcpSyncClient.callTool(request);

        String info = result.content().stream().filter(c->c instanceof McpSchema.TextContent).map(c -> ((McpSchema.TextContent) c).text()).findFirst().orElse("");;

        return info;
    }





}