package com.leadsrelay.iam;

import static org.assertj.core.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class WhatsAppProviderTests {
    @ParameterizedTest
    @CsvSource(delimiter='|', textBlock="""
        {"whatsapp_business_api_data":{"id":"123"}} | true
        {"id":"123","subscribed_fields":["messages"]} | true
        {"id":"123","whatsapp_business_api_data":{"id":"456"}} | false
        {"whatsapp_business_api_data":{"id":"123"},"subscribed_fields":["account_update"]} | false
        {"whatsapp_business_api_data":{"id":"123","subscribed_fields":["account_update"]}} | false
        """)
    void verifiesSubscribedAppAndMessageField(String subscription,boolean expected) throws Exception {
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v27.0/",exchange->{
            try(exchange) {
                String response=switch(exchange.getRequestMethod()+" "+exchange.getRequestURI().getPath()) {
                    case "GET /v27.0/waba/phone_numbers" -> "{\"data\":[{\"id\":\"phone\"}]}";
                    case "GET /v27.0/debug_token" -> """
                        {"data":{"is_valid":true,"app_id":"123",
                          "scopes":["whatsapp_business_management","whatsapp_business_messaging"]}}
                        """;
                    case "POST /v27.0/waba/subscribed_apps" -> "{\"success\":true}";
                    case "GET /v27.0/waba/subscribed_apps" -> "{\"data\":["+subscription+"]}";
                    default -> throw new AssertionError("Unexpected Graph request");
                };
                byte[] bytes=response.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200,bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            var client=new MetaGraphClient(new ObjectMapper(),"http://127.0.0.1:"+server.getAddress().getPort(),
                "123","fixture-secret","v27.0",1024);
            if(expected) {
                assertThat(client.verifyAndSubscribe("waba","phone","fixture-token").subscribed()).isTrue();
            } else {
                assertThatThrownBy(()->client.verifyAndSubscribe("waba","phone","fixture-token"))
                    .isInstanceOf(MetaGraphClient.GraphFailure.class).hasMessageContaining("subscription");
            }
        } finally {
            server.stop(0);
        }
    }

    @ParameterizedTest
    @CsvSource({
        "400, 131031, CONFIRMED_FAILURE, restricted",
        "400, 131026, CONFIRMED_FAILURE, recipient number",
        "401, 190, CONFIRMED_FAILURE, reconnect",
        "400, 132012, CONFIRMED_FAILURE, template parameters",
        "429, 130429, CONFIRMED_RETRYABLE, rate limit",
        "408, 408, UNCERTAIN, status update",
        "503, 503, UNCERTAIN, status update",
        "200, 0, UNCERTAIN, identifier"
    })
    void failuresAreActionableWithoutExposingProviderData(int status,int code,
            MetaGraphClient.SendOutcome outcome,String expected) throws Exception {
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/v27.0/phone/messages",exchange->{
            try(exchange) {
                exchange.getRequestBody().readAllBytes();
                String response="{\"error\":{\"code\":"+code+",\"message\":\"sensitive provider data\"}}";
                byte[] bytes=response.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status,bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            var client=new MetaGraphClient(new ObjectMapper(),"http://127.0.0.1:"+server.getAddress().getPort(),"","","v27.0",1024);
            var failure=catchThrowableOfType(MetaGraphClient.SendFailure.class,
                ()->client.sendMessage("phone","fixture-token",Map.of("type","template")));
            assertThat(failure).hasMessageContaining(expected).hasMessageNotContaining("sensitive");
            assertThat(failure.outcome).isEqualTo(outcome);
        } finally {
            server.stop(0);
        }
    }
}
