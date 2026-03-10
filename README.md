# melcloud-cli

A command-line interface for controlling Mitsubishi heat pumps via the [MELCloud](https://app.melcloud.com) API.

Built as a single-file [JBang](https://www.jbang.dev/) script using [Picocli](https://picocli.info/), [Jersey](https://eclipse-ee4j.github.io/jersey/) REST client, and Jakarta JSON-P.

## Requirements

- [JBang](https://www.jbang.dev/download/) — handles Java and all dependencies automatically
- A MELCloud account linked to your Mitsubishi device

## Installation

```bash
# Install JBang (if not already installed)
curl -Ls https://sh.jbang.dev | bash -s - app setup

# Make the script executable
chmod +x melcloud.java

# Optionally install as a named command
jbang app install melcloud.java
```

Once installed you can use `melcloud` directly. Otherwise prefix all commands with `jbang melcloud.java`.

## Usage

### Login

Authenticate once — credentials are not stored, only the session token and device ID.

```bash
melcloud login --email you@example.com --password
# password is prompted interactively if --password is given without a value
```

Session is saved to `~/.melcloud.json`.

### Status

```bash
melcloud status
```

```
Device   : Big Zitrone
Power    : Off
Mode     : Heating
Set Temp : 22.0°C
Room Temp: 15.0°C
Fan Speed: Auto
```

### Power On / Off

```bash
melcloud on
melcloud off
```

### Presets

Presets are configured in the MELCloud app and stored server-side. The CLI fetches them dynamically — no hardcoded names.

List available presets:

```bash
melcloud presets
```

```
Name                  Power       Mode        Temp
-------------------------------------------------------
Heizen                On          Heating     22.0°C
Minimum Heizen        On          Heating     20.0°C
```

Apply a preset by name (case-insensitive):

```bash
melcloud preset "Heizen"
melcloud preset "minimum heizen"
```

## Configuration

`~/.melcloud.json` stores the session token and device information after login:

```json
{
  "contextKey": "...",
  "email": "you@example.com",
  "deviceId": 12345678,
  "buildingId": 123456,
  "deviceName": "My Device"
}
```

The session token expires after some time. Re-run `melcloud login` if commands start failing with auth errors.

## Technical Notes

The MELCloud API is undocumented. The endpoints and request/response structures were reverse-engineered from browser network traffic.

| Endpoint | Method | Purpose |
|---|---|---|
| `/Login/ClientLogin3` | POST | Authenticate, returns `ContextKey` |
| `/User/ListDevices` | GET | List buildings/devices and their current state |
| `/Device/SetAta` | POST | Control an air-to-air device |

All authenticated requests require the `X-MitsContextKey` header.

The `EffectiveFlags` field in `SetAta` is a bitmask that tells the API which fields to apply:

| Flag | Value |
|---|---|
| Power | 1 |
| OperationMode | 2 |
| SetTemperature | 4 |
| FanSpeed | 8 |
| VaneVertical | 16 |
| VaneHorizontal | 256 |
