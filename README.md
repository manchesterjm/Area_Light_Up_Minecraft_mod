# LightUp

A Minecraft Fabric mod that automatically places torches in dark areas to prevent mob spawning. Uses an efficient grid-based placement system.

[![Modrinth](https://img.shields.io/modrinth/dt/area-light-up?logo=modrinth&label=Modrinth)](https://modrinth.com/mod/area-light-up)
![Minecraft](https://img.shields.io/badge/Minecraft-1.21.11-green)
![Fabric](https://img.shields.io/badge/Mod%20Loader-Fabric-blue)
![License](https://img.shields.io/badge/License-MIT-yellow)

## Features

- **Preview before placing** - See exactly how many torches are needed with stack breakdown
- **Grid-based algorithm** - Efficient placement every 12 blocks (torch light reaches 14)
- **Survival & OP modes** - Uses inventory in survival, unlimited in creative/OP
- **Configurable radius** - 8 to 128 blocks
- **Server-friendly** - Places ~10 torches/second to avoid lag

## Commands

| Command | Description |
|---------|-------------|
| `/lightup` | Preview with default radius (64 blocks) |
| `/lightup <radius>` | Preview with custom radius (8-128 blocks) |
| `/lightup stop` | Stop the current task |
| `/lightup help` | Show all commands |

## How It Works

### Preview System
Before placing any torches, the mod scans the area and shows:
- **Torches needed** with stack breakdown (e.g., "3840 (60 stacks)")
- **Inventory comparison** (survival mode)
- **Crafting materials** if you're short on torches

Click **[START]** to begin or do nothing to cancel.

### Game Modes

| Mode | Who | Behavior |
|------|-----|----------|
| **OP Mode** | Players with permission level 2+ | Unlimited torches |
| **Survival Mode** | Regular players | Uses torches from inventory |

### Algorithm
1. Creates a grid of positions every 12 blocks apart (torch light reaches 14 blocks, ensuring overlap)
2. Places ONE torch per tick to avoid server lag (~10 torches/second)
3. After grid completion, does a cleanup scan for any missed dark spots
4. Progress updates every 50 torches

### Torch Placement Validation
A position is valid if:
- Position is air
- Block above is air (prevents underwater placement)
- Block below is solid
- Block light level is 0 (actually dark)

## Installation

1. Install [Fabric Loader](https://fabricmc.net/use/installer/) for Minecraft 1.21.11
2. Install [Fabric API](https://modrinth.com/mod/fabric-api)
3. Download the latest release from [Releases](https://github.com/manchesterjm/Area_Light_Up_Minecraft_mod/releases)
4. Place the `.jar` file in your `mods` folder

## Building from Source

Requires Java 21 and Gradle.

```bash
git clone https://github.com/manchesterjm/Area_Light_Up_Minecraft_mod.git
cd Area_Light_Up_Minecraft_mod
./gradlew build
```

The built jar will be in `build/libs/`.

## Dependencies

- Minecraft 1.21.11
- Fabric Loader 0.18.4+
- Fabric API 0.140.2+

## License

MIT License - see [LICENSE](LICENSE) for details.
