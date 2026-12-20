package com.aicc.eventmanagement.services;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class MigrationResourceTest {
    @Test
    void everyDatabaseMigrationHasAUniqueVersion() throws Exception {
        var scripts = new PathMatchingResourcePatternResolver().getResources("classpath*:db/migration/V*__*.sql");
        assertThat(scripts).isNotEmpty();
        var versions = new HashMap<String, String>();
        for (var script : scripts) {
            String filename = script.getFilename();
            String version = filename.substring(1, filename.indexOf("__"));
            assertThat(versions.putIfAbsent(version, filename))
                    .as("Duplicate migration version %s in %s", version, filename).isNull();
        }
    }

    @Test
    void brochureVenueCatalogAndLayoutCapacitiesMatchAiccSpecification() throws Exception {
        Map<String, Map<String, Integer>> expected = new LinkedHashMap<>();
        expected.put("Multipurpose I", Map.of("THEATRE", 4200, "CLASSROOM", 1509, "BANQUET", 2400, "CABARET", 1680));
        expected.put("Multipurpose II", Map.of("THEATRE", 4000, "CLASSROOM", 1548, "BANQUET", 2500, "CABARET", 1750));
        expected.put("Meeting Room 01", Map.of("THEATRE", 144, "CLASSROOM", 64, "BANQUET", 100, "CABARET", 70));
        expected.put("Meeting Room 02", Map.of("THEATRE", 168, "CLASSROOM", 68, "BANQUET", 100, "CABARET", 70));
        expected.put("Meeting Room 03", Map.of("THEATRE", 288, "CLASSROOM", 132, "BANQUET", 250, "CABARET", 175));
        expected.put("Meeting Room 04", Map.of("THEATRE", 189, "CLASSROOM", 88, "BANQUET", 140, "CABARET", 98));
        expected.put("Meeting Room 05", Map.of("THEATRE", 483, "CLASSROOM", 200, "BANQUET", 360, "CABARET", 252));
        expected.put("Meeting Room 06", Map.of("THEATRE", 264, "CLASSROOM", 132, "BANQUET", 200, "CABARET", 140));
        expected.put("Meeting Room 07", Map.of("THEATRE", 264, "CLASSROOM", 132, "BANQUET", 200, "CABARET", 140));
        expected.put("Meeting Room 08", Map.of("THEATRE", 716, "CLASSROOM", 376, "BANQUET", 620, "CABARET", 434));

        String v28 = new String(new ClassPathResource("db/migration/V28__aicc_venue_catalog.sql")
                .getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String v38 = new String(new ClassPathResource("db/migration/V38__brochure_layout_capacities.sql")
                .getInputStream().readAllBytes(), StandardCharsets.UTF_8);

        Pattern updatePattern = Pattern.compile(
                "layout_capacities\\s*=\\s*'(\\{[^']+\\})'\\s*WHERE\\s*name\\s*=\\s*'([^']+)'");
        Matcher matcher = updatePattern.matcher(v38);
        Map<String, String> parsedJsonByRoom = new HashMap<>();
        while (matcher.find()) {
            parsedJsonByRoom.put(matcher.group(2), matcher.group(1));
        }

        ObjectMapper mapper = new ObjectMapper();
        for (var entry : expected.entrySet()) {
            String room = entry.getKey();
            assertThat(v28).contains("'" + room + "'");
            String json = parsedJsonByRoom.get(room);
            assertThat(json).as("V38 layout capacities for %s", room).isNotNull();
            var layouts = entry.getValue();
            int maxCapacity = layouts.get("THEATRE");
            assertThat(LayoutCapacity.validate(json, maxCapacity)).isEqualTo(json);
            @SuppressWarnings("unchecked")
            Map<String, Integer> actual = mapper.readValue(json, Map.class);
            assertThat(actual).containsExactlyInAnyOrderEntriesOf(layouts);
        }
    }
}
