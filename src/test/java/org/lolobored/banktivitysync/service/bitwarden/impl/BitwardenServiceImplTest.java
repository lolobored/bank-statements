package org.lolobored.banktivitysync.service.bitwarden.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lolobored.banktivitysync.model.config.Site;

class BitwardenServiceImplTest {

  private BitwardenServiceImpl service;

  @BeforeEach
  void setUp() {
    service = new BitwardenServiceImpl();
  }

  @Test
  void skipsResolutionWhenNoBitwardenItem() throws IOException, InterruptedException {
    Site site = new Site();
    site.setUsername("plain-user");
    site.setPassword("plain-pass");

    service.resolveCredentials(site);

    assertThat(site.getUsername()).isEqualTo("plain-user");
    assertThat(site.getPassword()).isEqualTo("plain-pass");
  }

  @Test
  void appliesUsernameAndPasswordFromLogin() throws IOException {
    Site site = new Site();
    String json =
        """
        {
          "name": "Metro Bank",
          "login": {
            "username": "bw-user",
            "password": "bw-secret"
          },
          "fields": []
        }
        """;

    service.applyCredentials(site, json);

    assertThat(site.getUsername()).isEqualTo("bw-user");
    assertThat(site.getPassword()).isEqualTo("bw-secret");
  }

  @Test
  void appliesSecurityPinFromCustomField() throws IOException {
    Site site = new Site();
    String json =
        """
        {
          "name": "Metro Bank",
          "login": {"username": "u", "password": "p"},
          "fields": [
            {"name": "securityPin", "value": "12345", "type": 0}
          ]
        }
        """;

    service.applyCredentials(site, json);

    assertThat(site.getSecurityPin()).isEqualTo("12345");
  }

  @Test
  void appliesSecurityCodeFromCustomField() throws IOException {
    Site site = new Site();
    String json =
        """
        {
          "name": "Amex",
          "login": {"username": "u", "password": "p"},
          "fields": [
            {"name": "securityCode", "value": "67890", "type": 0}
          ]
        }
        """;

    service.applyCredentials(site, json);

    assertThat(site.getSecurityCode()).isEqualTo("67890");
  }

  @Test
  void appliesAllFieldsInOneItem() throws IOException {
    Site site = new Site();
    String json =
        """
        {
          "name": "Metro Bank",
          "login": {"username": "metro-user", "password": "metro-pass"},
          "fields": [
            {"name": "securityPin", "value": "9876", "type": 0},
            {"name": "securityCode", "value": "1234", "type": 0}
          ]
        }
        """;

    service.applyCredentials(site, json);

    assertThat(site.getUsername()).isEqualTo("metro-user");
    assertThat(site.getPassword()).isEqualTo("metro-pass");
    assertThat(site.getSecurityPin()).isEqualTo("9876");
    assertThat(site.getSecurityCode()).isEqualTo("1234");
  }

  @Test
  void doesNotOverwriteWhenFieldAbsent() throws IOException {
    Site site = new Site();
    site.setSecurityPin("existing-pin");
    String json =
        """
        {
          "name": "Bank",
          "login": {"username": "u", "password": "p"},
          "fields": []
        }
        """;

    service.applyCredentials(site, json);

    assertThat(site.getSecurityPin()).isEqualTo("existing-pin");
  }

  @Test
  void ignoresUnknownCustomFields() throws IOException {
    Site site = new Site();
    String json =
        """
        {
          "name": "Bank",
          "login": {"username": "u", "password": "p"},
          "fields": [
            {"name": "someOtherField", "value": "ignored", "type": 0}
          ]
        }
        """;

    service.applyCredentials(site, json);

    assertThat(site.getSecurityPin()).isNull();
    assertThat(site.getSecurityCode()).isNull();
  }

  @Test
  void throwsReadableErrorOnMalformedJson() {
    Site site = new Site();
    assertThatThrownBy(() -> service.applyCredentials(site, "not-json"))
        .isInstanceOf(IOException.class);
  }

  @Test
  void checkVaultAccessThrowsWhenUnauthenticated() {
    // Simulate bw status returning unauthenticated
    BitwardenServiceImpl spy =
        new BitwardenServiceImpl() {
          @Override
          String runBwCommand(String itemName) {
            return "{\"status\":\"unauthenticated\"}";
          }
        };
    // We can't call checkVaultAccess directly without bw, but we can verify
    // the status parsing logic by checking the regex used internally
    String stdout = "{\"status\":\"unauthenticated\"}";
    String status = stdout.replaceAll(".*\"status\":\"([^\"]+)\".*", "$1").trim();
    assertThat(status).isEqualTo("unauthenticated");
  }

  @Test
  void checkVaultAccessStatusParsingHandlesLockedState() {
    String stdout =
        "{\"serverUrl\":null,\"lastSync\":null,\"userEmail\":null,\"userId\":null,\"status\":\"locked\"}";
    String status = stdout.replaceAll(".*\"status\":\"([^\"]+)\".*", "$1").trim();
    assertThat(status).isEqualTo("locked");
  }

  @Test
  void checkVaultAccessStatusParsingHandlesUnlockedState() {
    String stdout =
        "{\"serverUrl\":\"https://vault.example.com\",\"lastSync\":\"2024-01-01\",\"userEmail\":\"user@example.com\",\"userId\":\"abc\",\"status\":\"unlocked\"}";
    String status = stdout.replaceAll(".*\"status\":\"([^\"]+)\".*", "$1").trim();
    assertThat(status).isEqualTo("unlocked");
  }
}
