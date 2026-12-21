package com.familyboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Guards the contract-first process: the public OpenAPI contract and
 * the copy served by Swagger UI must stay identical and generic.
 */
class OpenApiContractTest {
  @Test
  void servedContractMatchesCheckedInContract() throws Exception {
    Path repo = Path.of("..").toAbsolutePath().normalize();
    String contract = Files.readString(repo.resolve("docs/openapi.yaml"));
    String served = Files.readString(
        Path.of("src/main/resources/static/openapi.yaml"));
    assertEquals(contract, served);
    assertTrue(contract.contains("openapi: 3.0.3"));
    assertTrue(contract.contains("familyAccessToken:"));
    assertTrue(contract.contains("FamilySessionResponse:"));
    assertTrue(contract.contains("Controller -> Service -> Repository"));

    List<String> operationIds = Pattern.compile("operationId: (\\w+)")
        .matcher(contract).results()
        .map(match -> match.group(1))
        .toList();
    assertEquals(operationIds.size(), operationIds.stream().distinct().count());
    assertTrue(operationIds.size() >= 30);

    assertTrue(contract.contains("Example Family"));
    assertTrue(contract.contains("Member One"));
    assertFalse(contract.contains("@gmail.com"));
  }
}
