///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//DEPS info.picocli:picocli:4.7.6
//DEPS org.glassfish.jersey.core:jersey-client:3.1.9
//DEPS org.glassfish.jersey.media:jersey-media-json-processing:3.1.9
//DEPS org.glassfish.jersey.inject:jersey-hk2:3.1.9
//DEPS jakarta.json:jakarta.json-api:2.1.3
//DEPS org.eclipse.parsson:parsson:1.1.7

import jakarta.json.*;
import jakarta.ws.rs.client.*;
import jakarta.ws.rs.core.*;
import org.glassfish.jersey.client.ClientConfig;
import org.glassfish.jersey.jsonp.JsonProcessingFeature;
import picocli.CommandLine;
import picocli.CommandLine.*;

import java.io.IOException;
import java.nio.file.*;
import java.util.concurrent.Callable;
import java.util.logging.*;

@Command(
    name = "melcloud",
    mixinStandardHelpOptions = true,
    version = "1.0",
    description = "CLI for Mitsubishi MELCloud climate control",
    subcommands = {
        melcloud.LoginCmd.class,
        melcloud.StatusCmd.class,
        melcloud.OnCmd.class,
        melcloud.OffCmd.class,
        melcloud.PresetsCmd.class,
        melcloud.PresetCmd.class,
        CommandLine.HelpCommand.class
    }
)
public class melcloud implements Callable<Integer> {

    static final String BASE_URL   = "https://app.melcloud.com/Mitsubishi.Wifi.Client";
    static final Path   CONFIG_FILE = Path.of(System.getProperty("user.home"), ".melcloud.json");

    // EffectiveFlags bitmask values (reverse-engineered from web app traffic)
    static final int FLAG_POWER           =   1;
    static final int FLAG_OPERATION_MODE  =   2;
    static final int FLAG_SET_TEMPERATURE =   4;
    static final int FLAG_FAN_SPEED       =   8;
    static final int FLAG_VANE_VERTICAL   =  16;
    static final int FLAG_VANE_HORIZONTAL = 256;

    public static void main(String[] args) {
        // Suppress noisy Jersey/JUL startup warnings
        Logger.getLogger("org.glassfish.jersey").setLevel(Level.SEVERE);
        Logger.getLogger("com.sun.jersey").setLevel(Level.SEVERE);
        System.exit(new CommandLine(new melcloud()).execute(args));
    }

    @Override
    public Integer call() {
        CommandLine.usage(this, System.out);
        return 0;
    }

    // ── Config ───────────────────────────────────────────────────────────────

    static JsonObject loadConfig() {
        if (!Files.exists(CONFIG_FILE)) return Json.createObjectBuilder().build();
        try (var r = Json.createReader(Files.newBufferedReader(CONFIG_FILE))) {
            return r.readObject();
        } catch (IOException e) {
            return Json.createObjectBuilder().build();
        }
    }

    static void saveConfig(JsonObject config) throws IOException {
        Files.writeString(CONFIG_FILE, config.toString());
    }

    static String requireContextKey() {
        var key = loadConfig().getString("contextKey", null);
        if (key == null) {
            System.err.println("Not logged in. Run: melcloud login --email <email> --password <password>");
            System.exit(1);
        }
        return key;
    }

    static int requireDeviceId() {
        var id = loadConfig().getInt("deviceId", -1);
        if (id == -1) {
            System.err.println("No device found in config. Run: melcloud login");
            System.exit(1);
        }
        return id;
    }

    // ── HTTP client ──────────────────────────────────────────────────────────

    static Client httpClient() {
        return ClientBuilder.newClient(
            new ClientConfig().register(JsonProcessingFeature.class)
        );
    }

    // ── API calls ────────────────────────────────────────────────────────────

    static JsonObject apiLogin(String email, String password) {
        var body = Json.createObjectBuilder()
            .add("Email",           email)
            .add("Password",        password)
            .add("Language",        0)
            .add("AppVersion",      "1.38.4.0")
            .add("Persist",         false)
            .add("CaptchaResponse", JsonValue.NULL)
            .build();

        var resp = httpClient()
            .target(BASE_URL).path("/Login/ClientLogin3")
            .request(MediaType.APPLICATION_JSON)
            .post(Entity.json(body));

        if (resp.getStatus() != 200)
            throw new RuntimeException("Login failed: HTTP " + resp.getStatus());

        var result  = resp.readEntity(JsonObject.class);
        int errorId = result.getInt("ErrorId", 0);
        if (errorId != 0)
            throw new RuntimeException("Login error: " + result.getString("ErrorMessage", "ErrorId=" + errorId));

        return result;
    }

    static JsonArray apiListDevices(String contextKey) {
        var resp = httpClient()
            .target(BASE_URL).path("/User/ListDevices")
            .request(MediaType.APPLICATION_JSON)
            .header("X-MitsContextKey", contextKey)
            .get();

        if (resp.getStatus() != 200)
            throw new RuntimeException("ListDevices failed: HTTP " + resp.getStatus());

        return resp.readEntity(JsonArray.class);
    }

    static JsonObject apiSetAta(String contextKey, JsonObject body) {
        var resp = httpClient()
            .target(BASE_URL).path("/Device/SetAta")
            .request(MediaType.APPLICATION_JSON)
            .header("X-MitsContextKey", contextKey)
            .post(Entity.json(body));

        if (resp.getStatus() != 200)
            throw new RuntimeException("SetAta failed: HTTP " + resp.getStatus());

        return resp.readEntity(JsonObject.class);
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    /** Returns the first device entry (the wrapper object, not Device sub-object). */
    static JsonObject getFirstDeviceEntry(String contextKey) {
        return apiListDevices(contextKey)
            .getJsonObject(0)
            .getJsonObject("Structure")
            .getJsonArray("Devices")
            .getJsonObject(0);
    }

    static String operationModeName(int mode) {
        return switch (mode) {
            case 1 -> "Heating";
            case 2 -> "Dry";
            case 3 -> "Cooling";
            case 7 -> "Auto";
            case 8 -> "Fan";
            default -> "Unknown (" + mode + ")";
        };
    }

    // ── Subcommands ──────────────────────────────────────────────────────────

    @Command(name = "login", description = "Authenticate with MELCloud and store session")
    static class LoginCmd implements Callable<Integer> {

        @Option(names = {"-e", "--email"}, required = true, description = "MELCloud account email")
        String email;

        @Option(names = {"-p", "--password"}, required = true, interactive = true, arity = "0..1",
                description = "MELCloud account password (prompted if omitted)")
        String password;

        @Override
        public Integer call() throws Exception {
            System.out.print("Authenticating... ");
            var result    = apiLogin(email, password);
            var loginData = result.getJsonObject("LoginData");
            var contextKey = loginData.getString("ContextKey");
            System.out.println("OK");

            System.out.print("Fetching devices... ");
            var deviceEntry = getFirstDeviceEntry(contextKey);
            int deviceId    = deviceEntry.getInt("DeviceID");
            int buildingId  = deviceEntry.getInt("BuildingID");
            String name     = deviceEntry.getString("DeviceName");
            System.out.println("OK");

            saveConfig(Json.createObjectBuilder()
                .add("contextKey", contextKey)
                .add("email",      email)
                .add("deviceId",   deviceId)
                .add("buildingId", buildingId)
                .add("deviceName", name)
                .build());

            System.out.printf("Logged in as : %s%n", loginData.getString("Name"));
            System.out.printf("Device       : %s (ID: %d)%n", name, deviceId);
            System.out.printf("Config saved : %s%n", CONFIG_FILE);
            return 0;
        }
    }

    @Command(name = "status", description = "Show current device status")
    static class StatusCmd implements Callable<Integer> {

        @Override
        public Integer call() {
            var contextKey  = requireContextKey();
            var deviceEntry = getFirstDeviceEntry(contextKey);
            var device      = deviceEntry.getJsonObject("Device");

            boolean power   = device.getBoolean("Power");
            int     mode    = device.getInt("OperationMode");
            double  setTemp = device.getJsonNumber("SetTemperature").doubleValue();
            double  room    = device.getJsonNumber("RoomTemperature").doubleValue();
            int     fan     = device.getInt("FanSpeed");

            System.out.printf("Device   : %s%n", deviceEntry.getString("DeviceName"));
            System.out.printf("Power    : %s%n", power ? "On" : "Off");
            System.out.printf("Mode     : %s%n", operationModeName(mode));
            System.out.printf("Set Temp : %.1f°C%n", setTemp);
            System.out.printf("Room Temp: %.1f°C%n", room);
            System.out.printf("Fan Speed: %s%n", fan == 0 ? "Auto" : String.valueOf(fan));
            return 0;
        }
    }

    @Command(name = "on", description = "Turn the device on")
    static class OnCmd implements Callable<Integer> {

        @Override
        public Integer call() {
            apiSetAta(requireContextKey(), Json.createObjectBuilder()
                .add("DeviceID",       requireDeviceId())
                .add("DeviceType",     0)
                .add("Power",          true)
                .add("EffectiveFlags", FLAG_POWER)
                .build());
            System.out.println("On.");
            return 0;
        }
    }

    @Command(name = "off", description = "Turn the device off")
    static class OffCmd implements Callable<Integer> {

        @Override
        public Integer call() {
            apiSetAta(requireContextKey(), Json.createObjectBuilder()
                .add("DeviceID",       requireDeviceId())
                .add("DeviceType",     0)
                .add("Power",          false)
                .add("EffectiveFlags", FLAG_POWER)
                .build());
            System.out.println("Off.");
            return 0;
        }
    }

    @Command(name = "presets", description = "List all available presets")
    static class PresetsCmd implements Callable<Integer> {

        @Override
        public Integer call() {
            var contextKey  = requireContextKey();
            var deviceEntry = getFirstDeviceEntry(contextKey);
            var presets     = deviceEntry.getJsonArray("Presets");

            if (presets.isEmpty()) {
                System.out.println("No presets configured.");
                return 0;
            }

            System.out.printf("%-20s  %-10s  %-10s  %s%n", "Name", "Power", "Mode", "Temp");
            System.out.println("-".repeat(55));
            for (var p : presets) {
                var preset = (JsonObject) p;
                System.out.printf("%-20s  %-10s  %-10s  %.1f°C%n",
                    preset.getString("NumberDescription"),
                    preset.getBoolean("Power") ? "On" : "Off",
                    operationModeName(preset.getInt("OperationMode")),
                    preset.getJsonNumber("SetTemperature").doubleValue());
            }
            return 0;
        }
    }

    @Command(name = "preset", description = "Apply a preset by name (case-insensitive)")
    static class PresetCmd implements Callable<Integer> {

        @Parameters(index = "0", description = "Preset name (e.g. 'Heizen', 'Minimum Heizen')")
        String name;

        @Override
        public Integer call() {
            var contextKey  = requireContextKey();
            var deviceEntry = getFirstDeviceEntry(contextKey);
            int deviceId    = deviceEntry.getInt("DeviceID");
            var presets     = deviceEntry.getJsonArray("Presets");

            // Find preset by name (case-insensitive)
            JsonObject match = null;
            for (var p : presets) {
                var preset = (JsonObject) p;
                if (preset.getString("NumberDescription").equalsIgnoreCase(name)) {
                    match = preset;
                    break;
                }
            }

            if (match == null) {
                System.err.printf("Preset '%s' not found. Run 'melcloud presets' to list available presets.%n", name);
                return 1;
            }

            // EffectiveFlags: apply all preset fields
            int flags = FLAG_POWER | FLAG_OPERATION_MODE | FLAG_SET_TEMPERATURE
                      | FLAG_FAN_SPEED | FLAG_VANE_VERTICAL | FLAG_VANE_HORIZONTAL;

            apiSetAta(contextKey, Json.createObjectBuilder()
                .add("DeviceID",        deviceId)
                .add("DeviceType",      0)
                .add("Power",           match.getBoolean("Power"))
                .add("OperationMode",   match.getInt("OperationMode"))
                .add("SetTemperature",  match.getJsonNumber("SetTemperature").doubleValue())
                .add("SetFanSpeed",     match.getInt("FanSpeed"))
                .add("VaneHorizontal",  match.getInt("VaneHorizontal"))
                .add("VaneVertical",    match.getInt("VaneVertical"))
                .add("EffectiveFlags",  flags)
                .build());

            System.out.printf("Preset '%s' applied: %s • %s • %.1f°C%n",
                match.getString("NumberDescription"),
                match.getBoolean("Power") ? "On" : "Off",
                operationModeName(match.getInt("OperationMode")),
                match.getJsonNumber("SetTemperature").doubleValue());
            return 0;
        }
    }
}
