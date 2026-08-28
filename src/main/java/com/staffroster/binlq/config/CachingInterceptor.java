package com.staffroster.binlq.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import okhttp3.Interceptor;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import okio.Buffer;

@Component
public class CachingInterceptor implements Interceptor {

    private static final Logger log = LoggerFactory.getLogger(CachingInterceptor.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Value("${spring.ai.openai.base-url}")
    private String gatewayApiUrl;

    @Override
    public Response intercept(Chain chain) throws IOException {

        Request request = chain.request();

        boolean isGatewayRequest = URI.create(gatewayApiUrl).getHost().equals(request.url().host());
        RequestBody requestBody = request.body();

        if (!isGatewayRequest || requestBody == null) {
            return chain.proceed(request);
        }

        Buffer buffer = new Buffer();
        requestBody.writeTo(buffer);
        String body = buffer.readUtf8();

        // estendi il timeout SOLO per questa chiamata, indipendentemente dal client
        Chain extendedChain = chain
                .withReadTimeout(5, java.util.concurrent.TimeUnit.MINUTES)
                .withConnectTimeout(30, java.util.concurrent.TimeUnit.SECONDS);

        try {
            ObjectNode root = (ObjectNode) MAPPER.readTree(body);
            ObjectNode gateway = MAPPER.createObjectNode().put("caching", "auto");
            ObjectNode providerOptions = root.with("providerOptions");
            providerOptions.set("gateway", gateway);

            byte[] newBody = MAPPER.writeValueAsBytes(root);
            log.info("Injected providerOptions.gateway.caching=auto");

            Request newRequest = request.newBuilder().method(request.method(),
                    RequestBody.create(newBody, requestBody.contentType())).build();

            return extendedChain.proceed(newRequest);
        }
        catch (Exception e) {
            log.warn("Could not inject gateway caching options.");
            return extendedChain.proceed(request);
        }
    }
}