package dev.semmalexx.switchback;

import static dev.semmalexx.switchback.Model.*;

import java.nio.file.*;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class SwitchbackApplication {
  public static void main(String[] args) {
    SpringApplication.run(SwitchbackApplication.class, args);
  }

  @Bean
  Database database() throws Exception {
    String location = System.getenv().getOrDefault("SWITCHBACK_CONFIG", ".switchback/config.json");
    require(
        Files.isRegularFile(Path.of(location)),
        500,
        "workspace_required",
        "Create the private local PostgreSQL workspace before starting Switchback.");
    return new Database(read(Files.readString(Path.of(location)), Config.class));
  }

  @Bean
  Store store(Database db) throws Exception {
    Store store = new Store(db);
    store.seedPacks();
    if (store.sources().isEmpty()) store.createSource("Catalog sandbox");
    store.recover();
    return store;
  }

  @Bean(destroyMethod = "close")
  Runner runner(Store store) {
    return new Runner(store);
  }
}
