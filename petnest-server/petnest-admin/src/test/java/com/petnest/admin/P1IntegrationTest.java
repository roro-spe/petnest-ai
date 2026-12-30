package com.petnest.admin;

import com.aliyun.oss.OSS;
import com.aliyun.oss.model.OSSObject;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.support.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class P1IntegrationTest {
    @Test void privateObjectsRoundTripAndRollback() throws Exception {
        var client=mock(OSS.class);
        var objects=new CareObjects(client,"fixture");
        var bytes=new byte[]{1,2,3};
        var object=new OSSObject();
        object.setObjectContent(new ByteArrayInputStream(bytes));
        when(client.getObject("fixture","petnest/care/test")).thenReturn(object);
        TransactionSynchronizationManager.initSynchronization();
        try{
            String key=objects.put("test",bytes,"image/png");
            verify(client).putObject(eq("fixture"),eq(key),any(InputStream.class),any());
            assertArrayEquals(bytes,objects.read(key));
            TransactionSynchronizationManager.getSynchronizations().get(0).afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
            verify(client).deleteObject("fixture",key);
        }finally{TransactionSynchronizationManager.clearSynchronization();}
    }

    @Test void toolSelectionAndStreamingUseOpenAiProtocol() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var mapper=new ObjectMapper();
        var received=new java.util.concurrent.atomic.AtomicBoolean();
        server.createContext("/v1/chat/completions",exchange->{
            var request=mapper.readTree(exchange.getRequestBody());
            boolean stream=request.path("stream").asBoolean();
            if(!stream)received.set(request.path("tools").size()==4);
            String response=stream ? """
                data: {"id":"test","model":"fixture","object":"chat.completion.chunk","created":1,"choices":[{"index":0,"delta":{"role":"assistant","content":"可"},"finish_reason":null}]}

                data: {"id":"test","model":"fixture","object":"chat.completion.chunk","created":1,"choices":[{"index":0,"delta":{"content":"以"},"finish_reason":null}]}

                data: {"id":"test","model":"fixture","object":"chat.completion.chunk","created":1,"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}

                data: [DONE]

                """ : """
                {"id":"test","model":"fixture","object":"chat.completion","created":1,"choices":[{"index":0,"message":{"role":"assistant","tool_calls":[{"id":"call1","type":"function","function":{"name":"readMyPetCare","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}
                """;
            byte[] payload=response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type",stream?"text/event-stream":"application/json");
            exchange.sendResponseHeaders(200,payload.length);
            exchange.getResponseBody().write(payload);
            exchange.close();
        });
        server.start();
        try {
            var env=new MockEnvironment().withProperty("AI_BASE_URL","http://127.0.0.1:"+server.getAddress().getPort())
                .withProperty("AI_API_KEY","fixture").withProperty("AI_MODEL","fixture");
            var ai=new AiProviders(env,mapper);
            assertEquals("readMyPetCare",ai.chooseTool("它今天吃饭了吗","无"));
            assertTrue(received.get());
            var parts=new ArrayList<String>();
            assertEquals("可以",ai.streamPolicy(Map.of("question","测试"),parts::add));
            assertEquals("可以",String.join("",parts));
        } finally {server.stop(0);}
    }
}
