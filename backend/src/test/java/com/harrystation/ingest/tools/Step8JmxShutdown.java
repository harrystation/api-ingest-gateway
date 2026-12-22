package com.harrystation.ingest.tools;

import javax.management.MBeanServerConnection;
import javax.management.ObjectName;
import javax.management.remote.JMXConnector;
import javax.management.remote.JMXConnectorFactory;
import javax.management.remote.JMXServiceURL;

/**
 * Calls Spring Boot's built-in SpringApplicationAdminMXBean shutdown operation.
 * The measured application is started with spring.application.admin.enabled=true
 * and local JMX remote access. This exercises the real packaged graceful
 * shutdown rather than invoking an internal method in a unit test.
 */
public final class Step8JmxShutdown {

    private Step8JmxShutdown() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            throw new IllegalArgumentException("usage: Step8JmxShutdown <jmxPort>");
        }
        int port = Integer.parseInt(args[0]);
        JMXServiceURL url = new JMXServiceURL(
            "service:jmx:rmi:///jndi/rmi://127.0.0.1:" + port + "/jmxrmi");
        JMXConnector connector = JMXConnectorFactory.connect(url, null);
        try {
            MBeanServerConnection connection = connector.getMBeanServerConnection();
            ObjectName admin = new ObjectName(
                "org.springframework.boot:type=Admin,name=SpringApplication");
            System.out.println("JMX_SHUTDOWN_REQUESTING=" + port);
            System.out.flush();
            try {
                connection.invoke(admin, "shutdown", new Object[0], new String[0]);
                System.out.println("JMX_SHUTDOWN_REQUESTED=" + port);
            } catch (java.rmi.UnmarshalException | java.rmi.ServerException e) {
                // The server closes the RMI connection while the context is
                // shutting down; the shutdown request itself was delivered.
                System.out.println("JMX_SHUTDOWN_CONNECTION_CLOSED=" + port);
            }
        } finally {
            try {
                connector.close();
            } catch (Exception ignored) {
                // The remote MXBean is intentionally going away.
            }
        }
    }
}
