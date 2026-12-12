package org.pnx.beacon.proxy.config;

import java.util.ArrayList;
import java.util.List;

/** What the setup wizard collected; starts with the values of the default config. */
final class SetupAnswers {

    /** One backend server. {@code transport} is a config name: raknet or nethernet. */
    record Server(String name, String address, boolean restricted, String transport) {
    }

    int port = 19132;
    String motd = "§bBeacon §7Network";
    int maxPlayers = 500;
    final List<Server> servers = new ArrayList<>();
    String firstServer = "lobby";
    /** The person went through the servers step once: coming back offers to keep the list. */
    boolean serversEntered;
    boolean onlineMode = true;
    String forwarding = "beacon";
    String database = "none";
    String databaseFile = "beacon.db";
    String databaseHost = "127.0.0.1";
    int databasePort = 3306;
    String databaseName = "beacon";
    String databaseUser = "beacon";
    String databasePassword = "";
    boolean api = false;
    int apiPort = 8080;

    SetupAnswers() {
        servers.add(new Server("lobby", "127.0.0.1:19133", false, "raknet"));
    }
}
