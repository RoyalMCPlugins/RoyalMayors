# RoyalMayors

Elections for a mayor whose perks apply to the whole server until the next one. Built on eco and libreforge.

- Elections that open and close by themselves on a calendar
- Candidates with perks made of libreforge effects
- A minister, the runner-up, who adds one perk
- Special candidates every few elections
- Rules for who can vote

## Requirements

Paper 26.2 or newer on Java 25, and eco (libreforge is bundled). Optional: the Eco plugins, other Royal plugins, EconGuard and PlaceholderAPI.

## Documentation

[Setup, commands and configuration](https://royalmcplugins.github.io/plugins/royalmayors/)

For developers: [API and events](https://royalmcplugins.github.io/plugins/royalmayors/#for-developers)

## Download

[GitHub releases](https://github.com/RoyalMCPlugins/RoyalMayors/releases)

## Building

Needs JDK 25. The jar for your server is the one in `bin/`.

```bash
./gradlew build
```

After an Auxilor update that moves libreforge, set `libreforge-version` in `gradle.properties` to the version in the server's `plugins/libreforge/versions/`, build, and check the jar:

```bash
tools/libreforge-abi-check.sh build/libs/RoyalMayors.jar <libreforge jar> <eco jar>
```

## License

[MIT](LICENSE)
