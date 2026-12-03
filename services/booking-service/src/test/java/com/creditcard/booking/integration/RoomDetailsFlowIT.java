package com.creditcard.booking.integration;

import com.creditcard.booking.domain.Room;
import com.creditcard.booking.domain.RoomPhoto;
import com.creditcard.booking.integration.support.CockroachTestContainer;
import com.creditcard.booking.repository.RoomRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/** V13 against a real CockroachDB: every seeded room has its details, amenities and three ordered photos,
 *  and the entity maps them (two eager collections plus an ordered photo list) without error. */
@SpringBootTest
@Testcontainers
@ActiveProfiles("test")
@DirtiesContext
class RoomDetailsFlowIT {

    @Container
    static GenericContainer<?> cockroach = CockroachTestContainer.newContainer();

    @DynamicPropertySource
    static void cockroachProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> CockroachTestContainer.jdbcUrl(cockroach));
        registry.add("spring.datasource.username", () -> "root");
        registry.add("spring.datasource.password", () -> "");
        registry.add("spring.kafka.bootstrap-servers", () -> "localhost:9092");
    }

    @Autowired
    private RoomRepository roomRepository;

    @Test
    void allEighteenSeededRooms_haveDetailsAmenitiesAndThreeOrderedPhotos() {
        List<Room> rooms = roomRepository.findAllByOrderByFloorAscPositionAsc();

        assertThat(rooms).hasSize(18);
        for (Room room : rooms) {
            assertThat(room.getDescription()).as("description of %s", room.getRoomNumber()).isNotBlank();
            assertThat(room.getMaxGuests()).isBetween(2, 5);
            assertThat(room.getSizeSqm()).isGreaterThanOrEqualTo(24);
            assertThat(room.getAmenities()).contains("WIFI", "TV", "AIR_CONDITIONING");
            List<RoomPhoto> photos = room.getPhotos();
            assertThat(photos).hasSize(3);
            assertThat(photos.get(0).getUrl()).startsWith("/rooms/room-");
            assertThat(photos.get(1).getUrl()).contains("bathroom");
            assertThat(photos.get(2).getUrl()).startsWith("/rooms/view-");
        }
    }

    @Test
    void roomsVaryByViewBathroomAndRate_acrossAndWithinFloors() {
        List<Room> rooms = roomRepository.findAllByOrderByFloorAscPositionAsc();

        Set<String> views = rooms.stream().map(Room::getRoomView).collect(Collectors.toSet());
        Set<String> bathrooms = rooms.stream().map(Room::getBathroom).collect(Collectors.toSet());
        assertThat(views).containsExactlyInAnyOrder("CITY", "GARDEN", "SUNNY");
        assertThat(bathrooms).containsExactlyInAnyOrder("PRIVATE_SHOWER", "PRIVATE_BATHTUB");
        assertThat(rooms.stream().map(Room::getNightlyRate).distinct().count()).isGreaterThan(8);
        assertThat(rooms.stream().filter(r -> r.getFloor() == 2).map(Room::getRoomView).distinct().count()).isGreaterThan(1);
    }
}
