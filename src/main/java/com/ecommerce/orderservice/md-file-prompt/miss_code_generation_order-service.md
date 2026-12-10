# Order Service Code Generation Prompt

## Prompt

Create a comprehensive Order Service microservice based on the provided requirements. Use Spring Boot 3.2.2 as the parent, Java 17, and Maven, with groupId `com.ecommerce`, artifactId `order-service` and version `1.0.0`.

Use the base package `com.ecommerce.orderservice`. The main class is `OrderServiceApplication.java`, with sub-packages `config`, `controller`, `model`, `repository`, `service`, `exception`, `security` and `kafka`. Under `src/main/resources`, include `application.yml` and `application-local.yml`.

Start with the core files, beginning with `pom.xml`, and then generate the remaining files in the structure above.

## Project Structure

```
order-service/
├── src/
│   └── main/
│       ├── java/
│       │   └── com/
│       │       └── ecommerce/
│       │           └── orderservice/
│       │               ├── OrderServiceApplication.java
│       │               ├── config/
│       │               ├── controller/
│       │               ├── model/
│       │               ├── repository/
│       │               ├── service/
│       │               ├── exception/
│       │               ├── security/
│       │               └── kafka/
│       └── resources/
│           ├── application.yml
│           └── application-local.yml
└── pom.xml
```

## Additional Instructions

1. Implement `dependencyManagement` in the `pom.xml` if the implementation in the code requires it.
2. If `@Value` is used in the code, add a value for that field in the respective properties files.
3. If `${...}` is used to retrieve a value anywhere in the code, add a value for it in the respective places.
4. Use proper package names and proper variable names.
5. Avoid comment lines and explanations in comments.
6. Generate complete code for each file.

## Notes

- This prompt was reconstructed from a dim, blurry screenshot. The wording of additional instruction 1 is partly inferred.
- The "provided requirements" are not visible in the screenshot. Attach them when using this prompt.
