# SVC Offline LAN

LAN and ZeroTier peer-to-peer UDP voice fallback for **Simple Voice Chat** (Fabric, client-side). Lets you talk on Minecraft servers that don't have the SVC plugin installed—no relay servers or port forwarding required.

## How it works
- Hooks into Simple Voice Chat's audio pipeline automatically when the server lacks the SVC plugin.
- Uses direct UDP peer-to-peer connections over local Wi-Fi/LAN or virtual LANs like **ZeroTier**.
- Includes custom in-game screens (`GroupScreen`, `LanScreen`) and HUD talking indicators.

## Limits
- Works on local LAN or virtual LANs (ZeroTier). Direct public-internet P2P behind NAT/CGNAT usually won't connect without a virtual LAN.
- Currently in testing (`0.2.0`)—expect rough edges or manual IP entry.
- Client-side only.

## Credits
- Built on top of the concept of [Simple Voice Chat Online](https://modrinth.com/mod/simple-voice-chat-online) and hooks into Simple Voice Chat.
- Made with help from Gemini and Claude.

## License
MIT
