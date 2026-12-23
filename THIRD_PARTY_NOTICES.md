# Third-party components

| Component | Use | License |
| --- | --- | --- |
| [Gradle Wrapper](https://github.com/gradle/gradle/blob/v9.9.4/LICENSE) | Repository build launcher | Apache-2.0 |
| [Blood](https://github.com/anomalyco/blood/blob/v0.0.19/LICENSE) | External compiler and runtime linked into application libraries | MIT |
| [Gson](https://github.com/google/gson/blob/main/LICENSE) | Clang JSON reader in the generator | Apache-2.0 |
| [JUnit](https://github.com/junit-team/junit-framework/blob/main/LICENSE.md) | Test suite | EPL-2.0 |
| [JMH](https://github.com/openjdk/jmh/blob/master/LICENSE) | Benchmarks | GPL-2.0 with Classpath Exception |

The compiler image downloads the official Blood release and Ubuntu build packages. The Java runtime JAR contains only Blood4J classes and project metadata. The plugin copies the Blood license to `META-INF/licenses/blood-LICENSE.txt` in the application JAR. Review any additional dependencies linked by your package before distribution.
