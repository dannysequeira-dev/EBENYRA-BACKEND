package com.ebenyra.wallet.dataaccess.wallet.mappers;

import static org.assertj.core.api.Assertions.assertThat;

import com.ebenyra.wallet.dataaccess.wallet.entities.ReceiptDocument;
import com.ebenyra.wallet.domain.service.dto.response.CommandResult;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** The stored receipt is a compatibility surface: receipts already written must read back unchanged. */
class ReceiptDocumentMapperTest {

    private static final UUID WALLET = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID MOVEMENT = UUID.fromString("00000000-0000-0000-0000-0000000000b2");

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void anAppliedResponseIsStoredWithTheDocumentFieldsInTheirOrder() {
        CommandResult result =
                new CommandResult(CommandResult.Status.APPLIED, null, WALLET, MOVEMENT, "90.00", "10.00", "EUR", 4);

        String stored = json.writeValueAsString(ReceiptDocumentMapper.document(result));

        assertThat(stored)
                .isEqualTo("{\"status\":\"APPLIED\",\"reason\":null,\"walletId\":\"" + WALLET + "\",\"movementId\":\""
                        + MOVEMENT + "\",\"available\":\"90.00\",\"held\":\"10.00\",\"currency\":\"EUR\","
                        + "\"walletVersion\":4}");
    }

    @Test
    void aHistoricalDeniedReceiptReadsBackAsTheSameResponse() {
        String historical = "{\"status\":\"DENIED\",\"reason\":\"INSUFFICIENT_FUNDS\",\"walletId\":\"" + WALLET
                + "\",\"movementId\":null,\"available\":\"5.00\",\"held\":\"0.00\",\"currency\":\"EUR\","
                + "\"walletVersion\":2}";

        CommandResult response = ReceiptDocumentMapper.response(json.readValue(historical, ReceiptDocument.class));

        assertThat(response)
                .isEqualTo(new CommandResult(
                        CommandResult.Status.DENIED, "INSUFFICIENT_FUNDS", WALLET, null, "5.00", "0.00", "EUR", 2));
    }

    @Test
    void everyStatusSurvivesTheRoundTrip() {
        for (CommandResult.Status status : CommandResult.Status.values()) {
            CommandResult result = new CommandResult(status, null, WALLET, null, "1.00", "0.00", "EUR", 1);

            assertThat(ReceiptDocumentMapper.response(ReceiptDocumentMapper.document(result)))
                    .isEqualTo(result);
        }
    }
}
