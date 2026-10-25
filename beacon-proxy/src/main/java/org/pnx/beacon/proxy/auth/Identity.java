package org.pnx.beacon.proxy.auth;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * A verified player identity.
 *
 * @param name              display name (gamertag)
 * @param xuid              Xbox user id, empty when not authenticated
 * @param uuid              identity UUID
 * @param identityPublicKey the client's key, base64; encryption with the player is derived from it
 * @param authenticated     whether Xbox Live vouched for the identity
 * @param minecraftId       PlayFab id, empty when unknown
 * @param titleId           Xbox title id of the client, empty when unknown
 * @param clientClaims      claims of the client JWT: skin, device, language...
 */
public record Identity(String name, String xuid, UUID uuid, String identityPublicKey, boolean authenticated,
                       String minecraftId, String titleId, Map<String, Object> clientClaims) {

    private static final String[] DEVICE_OS = {
            "Unknown", "Android", "iOS", "macOS", "FireOS", "GearVR", "HoloLens", "Windows", "Windows (x86)",
            "Dedicated", "tvOS", "PlayStation", "Switch", "Xbox", "Windows Phone", "Linux"
    };

    public Identity {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(xuid, "xuid");
        Objects.requireNonNull(uuid, "uuid");
        Objects.requireNonNull(identityPublicKey, "identityPublicKey");
        minecraftId = minecraftId == null ? "" : minecraftId;
        titleId = titleId == null ? "" : titleId;
        // JSON claims may hold nulls, which Map.copyOf rejects.
        clientClaims = Collections.unmodifiableMap(new LinkedHashMap<>(clientClaims));
    }

    /** Address the client typed to join, from the {@code ServerAddress} claim. */
    public String serverAddress() {
        Object value = clientClaims.get("ServerAddress");
        return value instanceof String s ? s : "";
    }

    public String deviceOs() {
        Object value = clientClaims.get("DeviceOS");
        if (value instanceof Number number) {
            int index = number.intValue();
            return index >= 0 && index < DEVICE_OS.length ? DEVICE_OS[index] : "Unknown";
        }
        return "Unknown";
    }

    public String gameVersion() {
        Object value = clientClaims.get("GameVersion");
        return value instanceof String s ? s : "";
    }
}
