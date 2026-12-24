# EternalWinter

A Paper plugin with two build targets maintained in this single repository.

## Supported builds

| Minecraft / Paper | Java | Maven profile | Output |
|---|---:|---|---|
| 1.20.1 | 17 | `paper-1.20.1` | `target/EternalWinter-1.20.1.jar` |
| 1.21.11 | 21 | `paper-1.21.11` | `target/EternalWinter-1.21.11.jar` |

## Build locally

Build the 1.20.1 jar with JDK 17:
```bash
mvn -Ppaper-1.20.1 clean package
```

Build the 1.21.11 jar with JDK 21:
```bash
mvn -Ppaper-1.21.11 clean package
```

GitHub Actions builds both targets independently and uploads them as separate workflow artifacts.

## Commands

- `/winter on` and `/winter off`
- `/winter world on|off`
- `/winter targetworld <world> on|off`
- `/winter status [world]`
- `/winter snowfall infinite on|off`

## Notes

The same Java source is shared by both targets. The Maven profile selects the matching Paper API, Java release, plugin `api-version`, and output JAR name. Keep shared code compatible with Java 17 and with APIs available in Paper 1.20.1 unless a version-specific compatibility layer is introduced.
