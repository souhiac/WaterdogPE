# Compiling from source

## Requirements

To compile WaterdogPE you need JDK 17.

### Recommended libraries and versions

- Project uses awesome Protocol library provided by CloudBurst. Their library should be compatible with WDPE.
- **For advanced users:** If you require using custom build of raknet library, you can change it inside of
  `gradle/libs.versions.toml` file using the `network` version. Local Maven overrides require `-PuseMavenLocal`.
  Leave this flag off for release builds.

## How to complete this guide

- To get latest WDPE source we recommend cloning our GitHub repository
  using `git clone https://github.com/souhiac/WaterdogPE.git`.
- cd into `WaterdogPE` folder.
- Compile sources using the Gradle Wrapper: `./gradlew build` (`gradlew.bat build` on Windows).
- Once Gradle finishes the build you can find your executable `Waterdog.jar` in the `build/libs` folder.
