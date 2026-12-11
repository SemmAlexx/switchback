import { defineConfig } from "@playwright/test";
export default defineConfig({
  testDir: "./tests",
  fullyParallel: false,
  workers: 1,
  retries: 0,
  timeout: 30000,
  reporter: [
    ["list"],
    ["json", { outputFile: "../.artifacts/browser-results.json" }],
  ],
  use: {
    baseURL: "http://127.0.0.1:8882",
    viewport: { width: 1440, height: 1000 },
    headless: true,
    launchOptions: { chromiumSandbox: true },
    trace: "retain-on-failure",
  },
  webServer: [
    {
      command:
        "cd .. && java -jar target/switchback-1.0.0.jar --server.port=8882",
      url: "http://127.0.0.1:8882/api/health",
      reuseExistingServer: false,
      timeout: 30000,
    },
    {
      command:
        "cd .. && python3 -m http.server 8883 --bind 127.0.0.1 --directory .artifacts/showcase-site",
      url: "http://127.0.0.1:8883",
      reuseExistingServer: false,
    },
  ],
});
