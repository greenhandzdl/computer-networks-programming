import java.io.*;
import java.net.*;

public class ServerClient {
    public ServerClient(int port) {
        EchoServerThread server = new EchoServerThread(port);
        server.start();
        Client client = new Client(port);
        client.start();
    }

    public static void main(String[] args) {
        new ServerClient(7777);
    }
}

class EchoServerThread extends Thread {
    int port;
    ServerSocket server;
    Socket socket;
    DataOutputStream outStream = null;
    DataInputStream inStream = null;

    public EchoServerThread(int port) {
        try {
            this.port = port;
            server = new ServerSocket(port);
        } catch (Exception e) {
            System.out.println(e.toString());
        }
    }

    public void run() {
        try {
            socket = server.accept();
            outStream = new DataOutputStream(socket.getOutputStream());
            inStream = new DataInputStream(socket.getInputStream());
            System.out.println("server is ok,please continue!");
            while (true) {
                String str = inStream.readUTF();
                System.out.println("The server receive String:" + str);
                outStream.writeUTF(str);
            }
        } catch (Exception e) {
            System.out.println(e.toString());
        }
    }
}

class Client extends Thread {
    int port;
    Socket socket;
    DataInputStream inStream = null;
    DataOutputStream outStream = null;

    public Client(int port) {
        try {
            this.port = port;
            socket = new Socket(InetAddress.getLocalHost(), port);
            inStream = new DataInputStream(socket.getInputStream());
            outStream = new DataOutputStream(socket.getOutputStream());
            System.out.println("client is ok,please continue!");
        } catch (Exception e) {
            System.out.println(e.toString());
        }
    }

    public void run() {
        try {
            while (true) {
                byte[] b = new byte[1024];
                int m = System.in.read(b);
                if (m <= 0) {
                    continue;
                }
                String str = new String(b, 0, m, "UTF-8").replaceAll("[\r\n]+$", "");
                if (str.isEmpty()) {
                    continue;
                }
                outStream.writeUTF(str);
                outStream.flush();
                str = inStream.readUTF();
                System.out.println("The client receive String:" + str);
            }
        } catch (Exception e) {
            System.out.println(e.toString());
        }
    }
}
