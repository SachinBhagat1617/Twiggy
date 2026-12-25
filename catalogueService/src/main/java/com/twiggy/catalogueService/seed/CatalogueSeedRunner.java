package com.twiggy.catalogueService.seed;

import java.nio.file.Path;

import com.twiggy.catalogueService.dto.DishInput;
import com.twiggy.catalogueService.dto.RestaurantInput;
import com.twiggy.catalogueService.service.CatalogueSeedService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
@Profile("seed")
public class CatalogueSeedRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(CatalogueSeedRunner.class);

    private final JsonMapper jsonMapper;
    private final CatalogueSeedService seedService;
    private final Path dataDirectory;

    public CatalogueSeedRunner(
            JsonMapper jsonMapper,
            CatalogueSeedService seedService,
            @Value("${TWIGGY_DATA_DIR:data/twiggy_genie_v1}") String dataDirectory) {
        this.jsonMapper = jsonMapper;
        this.seedService = seedService;
        this.dataDirectory = Path.of(dataDirectory);
    }

    @Override
    public void run(ApplicationArguments args) {
        RestaurantInput[] restaurants = jsonMapper.readValue(
                dataDirectory.resolve("restaurants.json").toFile(),
                RestaurantInput[].class);

        DishInput[] dishes = jsonMapper.readValue(
                dataDirectory.resolve("dishes.json").toFile(),
                DishInput[].class);

        seedService.importCatalogue(restaurants, dishes);
        log.info("Imported {} restaurants and {} dishes", restaurants.length, dishes.length);
    }
}
