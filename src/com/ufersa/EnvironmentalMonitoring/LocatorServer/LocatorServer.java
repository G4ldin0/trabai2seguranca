package com.ufersa.EnvironmentalMonitoring.LocatorServer;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.HashMap;

public class LocatorServer {
    HashMap<String, String> edgeServers;
    DatagramSocket socket;

    public LocatorServer() throws IOException {
        edgeServers = new HashMap<>(){
            {
                // deve ser igual aos servidores
                put("location1", null);
                put("location2", null);
                put("location3", null);
                put("datacenter", null);
        }};
        socket = new DatagramSocket(10000);
        System.out.println("Locator Server is running on port 10000...");
        loop();
    }

    private void loop() throws IOException {
        while (true){
            DatagramPacket p = new DatagramPacket(new byte[1024], 1024);
            socket.receive(p);
            String message = new String(p.getData(), 0, p.getLength());
            String[] parts = message.split(" ");

            String command = parts[0];

            switch (command) {
                case "locate":
                    if (parts.length < 2) {
                        socket.send(new DatagramPacket("invalid".getBytes(), "invalid".length(), p.getAddress(), p.getPort()));
                        System.out.println("debug: invalid request received (insufficient parts)");
                        continue;
                    }

                    String edgeServerId = parts[1];

                    String edgeServerInfo = edgeServers.get(edgeServerId);
                    if (edgeServerInfo != null) {
                        socket.send(new DatagramPacket(edgeServerInfo.getBytes(), edgeServerInfo.length(), p.getAddress(), p.getPort()));
                    } else {
                        socket.send(new DatagramPacket("not_found".getBytes(), "not_found".length(), p.getAddress(), p.getPort()));
                        System.out.println("debug: edge server not found for id " + edgeServerId);
                    }
                    break;

                case "register":
                    System.out.println("entrei");
                    if (parts.length < 5) {
                        socket.send(new DatagramPacket("invalid request".getBytes(), "invalid request".length(), p.getAddress(), p.getPort()));
                        System.out.println("debug: invalid request received (insufficient parts)");
                        continue;
                    }

                    String registerEdgeServerId = parts[1];
                    String registerEdgeServerIP = parts[2];
                    String registerEdgeServerPort = parts[3];
                    String registerEdgeServerPublicKey = parts[4];

                    if (!edgeServers.containsKey(registerEdgeServerId)) {
                        socket.send(new DatagramPacket("not_registered".getBytes(), "not_registered".length(), p.getAddress(), p.getPort()));
                        System.out.println(STR."debug: edge server id \{registerEdgeServerId} is not recognized");
                        continue;
                    }
                    try {
                        InetAddress.getByName(registerEdgeServerIP);
                        Integer.parseInt(registerEdgeServerPort);
                    } catch (Exception e) {
                        socket.send(new DatagramPacket("invalid_address".getBytes(), "invalid_address".length(), p.getAddress(), p.getPort()));
                        System.out.println(STR."debug: invalid IP address or port provided: \{registerEdgeServerIP}:\{registerEdgeServerPort}");
                        continue;
                    }

                    edgeServers.put(registerEdgeServerId, registerEdgeServerIP + " " + registerEdgeServerPort + " " + registerEdgeServerPublicKey);
                    socket.send(new DatagramPacket("registered".getBytes(), "registered".length(), p.getAddress(), p.getPort()));
                    System.out.println("debug: edge server " + registerEdgeServerId + " registered with IP " + registerEdgeServerIP + ":" + registerEdgeServerPort);
                    break;

                default:
                    socket.send(new DatagramPacket("invalid".getBytes(), "invalid".length(), p.getAddress(), p.getPort()));
                    System.out.println("debug: unknown command received: " + command);
                    break;
            }
        }
    }

    public static void main(String[] args) {
        try {
            new LocatorServer();
        } catch (IOException e) {
            e.printStackTrace();
        }
    }
}
