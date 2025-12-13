package com.ufersa.EnvironmentalMonitoring.Security;

import com.ufersa.EnvironmentalMonitoring.Server.DataCenterInterface;

import java.io.IOException;
import java.net.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

abstract public class BaseFireWall implements DataCenterInterface {
    private final DatagramSocket udpSocket;
    private final ServerSocket tcpSocket;
    private final ExecutorService threadPool;
    private volatile boolean running;
    private final int port;

    public BaseFireWall(int port) {
        this.port = port;
        this.running = true;
        this.threadPool = Executors.newScheduledThreadPool(20);

        try {
            // Inicializar socket UDP
            udpSocket = new DatagramSocket(port);
            System.out.println("Firewall: Socket UDP iniciado na porta " + port);

            // Inicializar socket TCP
            tcpSocket = new ServerSocket(port + 1); // TCP usa porta seguinte
            System.out.println("Firewall: Socket TCP iniciado na porta " + (port + 1));

            // Iniciar loops de recepção
            threadPool.submit(this::udpLoop);
            threadPool.submit(this::tcpLoop);

            System.out.println("Firewall: Sistema iniciado e aguardando conexões...");

        } catch (IOException e) {
            throw new RuntimeException("Erro ao inicializar Firewall: " + e.getMessage(), e);
        }
    }

    /**
     * Loop para receber pacotes UDP
     */
    private void udpLoop() {
        byte[] buffer = new byte[65535]; // Tamanho máximo de um datagrama UDP

        while (running) {
            try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                udpSocket.receive(packet);

                // Processar mensagem em thread separada
                final byte[] data = new byte[packet.getLength()];
                System.arraycopy(packet.getData(), 0, data, 0, packet.getLength());
                final InetAddress address = packet.getAddress();
                final int senderPort = packet.getPort();

                threadPool.submit(() -> {
                    try {
                        udpProcessMessage(data, address, senderPort);
                    } catch (Exception e) {
                        System.err.println("Firewall: Erro ao processar mensagem UDP: " + e.getMessage());
                        e.printStackTrace();
                    }
                });

            } catch (IOException e) {
                if (running) {
                    System.err.println("Firewall: Erro ao receber pacote UDP: " + e.getMessage());
                }
            }
        }
    }

    /**
     * Loop para aceitar conexões TCP
     */
    private void tcpLoop() {
        while (running) {
            try {
                Socket socket = tcpSocket.accept();
                System.out.println("Firewall: Nova conexão TCP aceita de " + socket.getRemoteSocketAddress());

                // Processar conexão em thread separada
                threadPool.submit(() -> {
                    try {
                        tcpProcessMessage(socket);
                    } catch (Exception e) {
                        System.err.println("Firewall: Erro ao processar conexão TCP: " + e.getMessage());
                        e.printStackTrace();
                    } finally {
                        try {
                            if (!socket.isClosed()) {
                                socket.close();
                            }
                        } catch (IOException e) {
                            System.err.println("Firewall: Erro ao fechar socket TCP: " + e.getMessage());
                        }
                    }
                });

            } catch (IOException e) {
                if (running) {
                    System.err.println("Firewall: Erro ao aceitar conexão TCP: " + e.getMessage());
                }
            }
        }
    }

    /**
     * Processa mensagens UDP recebidas
     * Deve ser implementado pelas classes concretas
     */
    protected abstract void udpProcessMessage(byte[] data, InetAddress address, int port);

    /**
     * Processa conexões TCP recebidas
     * Deve ser implementado pelas classes concretas
     */
    protected abstract void tcpProcessMessage(Socket socket);

    /**
     * Para o firewall de forma elegante
     */
    public void stop() {
        System.out.println("Firewall: Encerrando sistema...");
        running = false;

        // Fechar sockets
        if (udpSocket != null && !udpSocket.isClosed()) {
            udpSocket.close();
        }

        if (tcpSocket != null && !tcpSocket.isClosed()) {
            try {
                tcpSocket.close();
            } catch (IOException e) {
                System.err.println("Firewall: Erro ao fechar socket TCP: " + e.getMessage());
            }
        }

        // Encerrar thread pool
        if (threadPool != null && !threadPool.isShutdown()) {
            threadPool.shutdown();
            try {
                if (!threadPool.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS)) {
                    threadPool.shutdownNow();
                }
            } catch (InterruptedException e) {
                threadPool.shutdownNow();
            }
        }

        System.out.println("Firewall: Sistema encerrado.");
    }


}
