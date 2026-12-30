package com.petnest.admin;

import jakarta.jms.Session;
import javax.net.ssl.*;
import org.apache.qpid.jms.JmsQueue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named="PETNEST_IOT_BROWSE",matches="true")
class IotReadOnlyTest {
    @Test void browseWithoutConsuming() throws Exception {
        var uri = java.net.URI.create(System.getenv("IOT_AMQP_URL"));
        if (!"amqps".equals(uri.getScheme())) throw new IllegalArgumentException("TLS required");
        try(var socket=(SSLSocket)SSLSocketFactory.getDefault().createSocket()){
            socket.connect(new java.net.InetSocketAddress(uri.getHost(),uri.getPort()),8000);
            socket.setSoTimeout(8000);
            var params=socket.getSSLParameters();
            params.setEndpointIdentificationAlgorithm("HTTPS");
            socket.setSSLParameters(params);
            socket.startHandshake();
            System.out.println("IoTDA TLS OK "+socket.getSession().getProtocol());
        }
        var factory=IotAmqpListener.factory(uri.toString());
        try(var connection=factory.createConnection("accessKey="+System.getenv("IOT_AMQP_ACCESS_KEY"),System.getenv("IOT_AMQP_ACCESS_CODE"))){
            connection.start();
            System.out.println("IoTDA AMQP login OK");
            try(var session=connection.createSession(false,Session.CLIENT_ACKNOWLEDGE);
                var browser=session.createBrowser(new JmsQueue(System.getenv("IOT_AMQP_QUEUE")))){
                boolean available=browser.getEnumeration().hasMoreElements();
                System.out.println("IoTDA browser OK, message available="+available);
            }
        }
    }
}
