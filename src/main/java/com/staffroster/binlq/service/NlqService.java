package com.staffroster.binlq.service;

import com.staffroster.binlq.model.NlqRequest;
import com.staffroster.binlq.model.NlqResponse;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.ai.chat.client.advisor.SimpleLoggerAdvisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

@Service
public class NlqService {

    private final SemanticLayerService semanticLayerService;
    private final LlmService llmService;
    private final QueryService queryService;
    private final ChatClient chatClient;

    private static final Logger log =
            LoggerFactory.getLogger(NlqService.class);

    public NlqService(SemanticLayerService semanticLayerService, LlmService llmService, QueryService queryService, ChatClient chatClient) {
        this.semanticLayerService = semanticLayerService;
        this.llmService = llmService;
        this.queryService = queryService;
        this.chatClient = chatClient;
    }

    //@Value("${llm.max-requests}")
    //private int maxRequests;

    @Value("${llm.max-attempts}")
    private int maxAttempts;


    private static final String SYSTEM_PROMPT = """
            You are a PostgreSQL expert working on a workforce management database.
            Your final goal is to generate a correct and safe PostgreSQL SELECT query from a natural language question.
            
            When answering, always output one line starting with "REASONING:" containing a \
            brief (1-2 sentence) explanation of your reasoning.
            
            Before generating the SQL, evaluate whether you already have all the information you need.
            If you DO NOT have enough information, use the available tools whenever you need to know actual column values,
            JSONB keys, or JSONB values.
            If you already have all the information you need, generate the SQL query directly,
            enclosed between ```sql and ```. Do not include anything else besides the REASONING line and the SQL block.
            
            Rules that ALWAYS apply to the SQL:
            - Generate ONLY SELECT queries. Never INSERT, UPDATE, DELETE, DROP or DDL.
            - Use ONLY the tables and columns documented in the provided schema.
            - For JSONB fields use correct PostgreSQL syntax (->, ->>, @>, jsonb_array_elements).
            - Return only the SQL block, enclosed between ```sql and ```, after the REASONING Line.
            - If you believe the database does not contain enough information to answer, signal it via:
              SELECT 'Insufficient information: [explain why].' AS message;
            
            Database schema:
            %s""";


    private static final String REQUEST_PROMPT =
            "\n\n Turn %d — requested information: %s" +
                    "\n %s \n\n" +
                    "Output a \"REASONING:\" line first, explaining briefly whether you now have enough " +
                    "information. Then either generate the SQL enclosed between ```sql and ```, or request " +
                    "more entries from the register with \"INFO: ...\".";


    public NlqResponse queryAndRepair(NlqRequest request) throws IOException {
        // String context = semanticLayerService.getContext("ridotto.yaml");
        String context = semanticLayerService.getContext("ddl.txt");

        log.debug("Sending the following query: " + request.getNlQuery());
        List<Message> messages = new ArrayList<>();
        messages.add(new SystemMessage(String.format(SYSTEM_PROMPT,context)));
        messages.add(new UserMessage(request.getNlQuery()));

        // crea il prompt utilizzando i messaggi registrati e poi chiama il modello
        // dalla chiamata estrae la chatResponse completa (sql, token, metadata, ecc)
        ChatResponse chatResponse = chatClient.prompt(new Prompt(messages))
                .advisors(new SimpleLoggerAdvisor())
                .call().chatResponse();

        String content = chatResponse.getResult().getOutput().getText();
        String sql = extractSql(content);

        // fino a che non faccio advisor registro solo il reasoning dopo le tool call
        String chainOfThought = "Final reasoning: " + extractCoT(content) + "\n ";

        if (sql == null) {
            log.warn("Model did not generate SQL. Content:\n{}", content);
            return new NlqResponse(request.getNlQuery(), null, null,
                    "Model did not generate SQL (format not followed or insufficient info).", chainOfThought);
        }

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
                messages.add(new AssistantMessage("```sql\n" + sql + "\n```"));
                messages.add(new UserMessage("The query above produced the following PostgresSQL error: " +
                        queryResults.error() + "Analyze it and generate the corresponding correct SQL query, enclosed between ```sql and ```.\""));

                ChatResponse correctionResponse = chatClient.prompt(new Prompt(messages)).call().chatResponse();
                String correctionContent = correctionResponse.getResult().getOutput().getText();

                String selfcorrectionSql = extractSql(correctionContent);

                chainOfThought = chainOfThought + "Self Correction - Turn: " + (attempts + 1) + ":     " + extractCoT(correctionContent) + "\n ";
                log.info("Generated new SQL after self-correction:\n {}", selfcorrectionSql);
                queryResults = queryService.execute(selfcorrectionSql);
                sql = selfcorrectionSql;
                attempts++;
            }
        }

        return new NlqResponse(request.getNlQuery(), sql, null,
                "Could not repair query in " + maxAttempts + " attempts.\nLast error: " + queryResults.error(),
                chainOfThought);

    }


    private String extractSql(String llmResponse) {
        Pattern pattern = Pattern.compile("```sql\\s*(.*?)\\s*```",
                Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
        Matcher matcher = pattern.matcher(llmResponse);

        String sql = null;
        if (matcher.find()) {
            sql = matcher.group(1).trim();
            log.debug("Extracted SQL query.");
        } else {
            log.warn("SQL block not found.");
        }
        return sql;
    }

    private String extractCoT(String llmResponse) {
        Pattern pattern = Pattern.compile("REASONING:\\s*(.*?)(?=\\n(?:INFO:|```sql)|$)",
                Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
        Matcher matcher = pattern.matcher(llmResponse);

        String cot = "";
        if (matcher.find()) {
            cot = matcher.group(1).trim();
            log.debug("Extracted CoT.");
        } else {
            log.warn("CoT block not found.");
        }
        return cot;
    }

}

/*
    public NlqResponse queryAndRepair(NlqRequest request) throws IOException {
        // String context = semanticLayerService.getContext("ridotto.yaml");
        String context = semanticLayerService.getContext("ddl.txt");
        String explorationRegister = semanticLayerService.getExplorationRegister();

        String fullPrompt = String.format(SYSTEM_PROMPT, context, explorationRegister, request.getNlQuery());

        int requests = 0;

        String sql = null;
        String chainOfThought = "";
        Set<String> prevRequests = new HashSet<String>();

        while (requests <= maxRequests) {
            String response = llmService.generate(fullPrompt, request.getNlQuery());
            sql = extractSql(response);

           chainOfThought = chainOfThought + "Turn "+ (requests+1) + ":     " + extractCoT(response) + "\n ";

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
                chainOfThought = chainOfThought + "Self Correction - Turn: "+ (attempts+1) + ":     " + extractCoT(response) + "\n ";

                log.info("Generated new SQL after self-correction:\n {}", selfcorrectionSql);
                queryResults = queryService.execute(selfcorrectionSql);
                attempts++;
                sql = selfcorrectionSql;
            }
        }
        return new NlqResponse(request.getNlQuery(), sql, null,
                "Could not repair query in " + maxAttempts + " attempts.\nLast error: " + queryResults.error(), chainOfThought);

    }

*/


/*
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


*/

