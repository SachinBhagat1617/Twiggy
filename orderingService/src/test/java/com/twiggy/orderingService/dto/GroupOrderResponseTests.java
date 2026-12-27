package com.twiggy.orderingService.dto;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import com.twiggy.orderingService.model.GroupCart;
import com.twiggy.orderingService.service.GroupCartService.View;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class GroupOrderResponseTests {
    @Test
    void onlyTheHostReceivesTheSavedAddressAndNoMemberReceivesCoordinates() {
        UUID host = UUID.randomUUID();
        UUID guest = UUID.randomUUID();
        Instant created = Instant.now();
        GroupCart group = new GroupCart(host, "R001", "Bengaluru", "Host delivery address",
                new BigDecimal("12.971234"), new BigDecimal("77.581234"), null, null, created);
        group.addMember(guest, created);
        View groupView = new View(group.snapshot(), null);
        JsonMapper mapper = JsonMapper.builder().build();

        var hostResponse = GroupOrderResponse.from(groupView, host);
        var guestResponse = GroupOrderResponse.from(groupView, guest);

        assertThat(hostResponse.getDeliveryLocation().getAddressText()).isEqualTo("Host delivery address");
        assertThat(guestResponse.getDeliveryLocation().getAddressText()).isNull();
        assertThat(guestResponse.getDeliveryLocation().getLabel()).isEqualTo("Host’s delivery location");
        assertThat(guestResponse.getDeliveryLocation().getCity()).isEqualTo("Bengaluru");
        assertThat(mapper.writeValueAsString(hostResponse)).doesNotContain("12.971234", "77.581234");
        assertThat(mapper.writeValueAsString(guestResponse)).doesNotContain("Host delivery address", "12.971234", "77.581234");
    }
}
