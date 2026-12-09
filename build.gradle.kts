plugins {
    java
    id("org.springframework.boot") version "4.2.0"
    id("io.spring.dependency-management") version "1.1.7"
}

group = "com.myhealthinsure"
version = "2.0.0"
description = "Hybrid GraphRAG (Neo4j) + VectorRAG (Chroma) health insurance benefits agent"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(17)
    }
}

repositories {
    mavenCentral()
}

val springAiVersion = "2.1.0"
val langgraph4jVersion = "1.9.11"

dependencyManagement {
    imports {
        mavenBom("org.springframework.ai:spring-ai-bom:$springAiVersion")
    }
}

dependencies {
    // REST API, auth
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server")

    // LLM + embeddings, handbook vector store, PDF ingestion
    implementation("org.springframework.ai:spring-ai-starter-model-openai")
    implementation("org.springframework.ai:spring-ai-chroma-store")
    implementation("org.springframework.ai:spring-ai-pdf-document-reader")

    // Agent flow
    implementation("org.bsc.langgraph4j:langgraph4j-core:$langgraph4jVersion")
    // Durable checkpoints: flows paused for a member's reply survive restarts.
    implementation("org.bsc.langgraph4j:langgraph4j-postgres-saver:$langgraph4jVersion")
    // Connection pool for that saver (no Spring JDBC auto-configuration, so CLI commands need no database).
    implementation("com.zaxxer:HikariCP")

    // Tracing: OpenTelemetry spans (HTTP, Spring AI model calls, flow steps, outbound calls), sent over OTLP
    implementation("org.springframework.boot:spring-boot-starter-opentelemetry")
    // Langfuse (LLM observability) is a second OTLP/HTTP span exporter, built in adapter/observability
    implementation("io.opentelemetry:opentelemetry-exporter-otlp")

    // Coverage graph
    implementation("org.neo4j.driver:neo4j-java-driver")

    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-starter-security-test")
    // In-memory SQL database for the paused-conversation table's tests.
    testImplementation("com.h2database:h2")
    testImplementation("io.opentelemetry:opentelemetry-sdk-testing")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// Maven built a parameter-name-aware jar via the Boot parent; keep that.
tasks.withType<JavaCompile> {
    options.compilerArgs.add("-parameters")
}

tasks.test {
    useJUnitPlatform()
}

// Only the executable jar, so `java -jar build/libs/*.jar` is unambiguous.
tasks.jar {
    enabled = false
}
