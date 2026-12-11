package io.reconcile.workspace;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Entry point for the transactional workspace and its database-backed workers. */
@SpringBootApplication
@EnableScheduling
@OpenAPIDefinition(info = @Info(title = "Reconcile Engine Workspace", version = "v1"))
public class WorkspaceApplication {

    public static void main(String[] args) {
        SpringApplication.run(WorkspaceApplication.class, args);
    }
}
