package com.twiggy.catalogueService.config;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Base64;
import java.util.List;
import java.util.Set;

import com.twiggy.catalogueService.controller.CatalogueQuoteController;
import com.twiggy.catalogueService.controller.RestaurantController;
import com.twiggy.catalogueService.controller.SignupOptionsController;
import com.twiggy.catalogueService.dto.CatalogueQuote;
import com.twiggy.catalogueService.repository.AllergenRepository;
import com.twiggy.catalogueService.repository.RestaurantRepository;
import com.twiggy.catalogueService.service.CatalogueMenuService;
import com.twiggy.catalogueService.service.CatalogueQuoteService;
import com.twiggy.catalogueService.service.CatalogueSearchService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

class CatalogueAccessConfigurationTests {
    private static final String GATEWAY_HEADER = "X-Twiggy-Gateway-Key";
    private static final String ORDERING_HEADER = "X-Twiggy-Ordering-Key";
    private static final String GATEWAY_KEY = testKey((byte) 1);
    private static final String ORDERING_KEY = testKey((byte) 2);
    private static final String QUOTE_PATH = "/internal/catalogue/quotes";
    private static final String RESTAURANTS_PATH = "/api/restaurants";
    private static final String SIGNUP_OPTIONS_PATH = "/api/signup/options";

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        CatalogueMenuService menuService = mock(CatalogueMenuService.class);
        CatalogueSearchService searchService = mock(CatalogueSearchService.class);
        CatalogueQuoteService quoteService = mock(CatalogueQuoteService.class);
        RestaurantRepository restaurants = mock(RestaurantRepository.class);
        AllergenRepository allergens = mock(AllergenRepository.class);
        when(searchService.search(any())).thenReturn(List.of());
        when(quoteService.quote(any())).thenReturn(new CatalogueQuote(List.of(), Set.of(), Set.of()));
        when(restaurants.findCities()).thenReturn(List.of("Bengaluru", "Chennai"));
        when(allergens.findCodes()).thenReturn(List.of("milk", "peanut"));

        var configuration = new CatalogueAccessConfiguration(GATEWAY_KEY, ORDERING_KEY, JsonMapper.builder().build());
        mvc = MockMvcBuilders.standaloneSetup(new RestaurantController(menuService, searchService),
                new CatalogueQuoteController(quoteService), new SignupOptionsController(restaurants, allergens))
                .addInterceptors(configuration)
                .build();
    }

    @Test
    void signupOptionsRequireGatewayAndExposeCatalogueChoices() throws Exception {
        mvc.perform(get(SIGNUP_OPTIONS_PATH))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("GATEWAY_REQUIRED"));
        mvc.perform(get(SIGNUP_OPTIONS_PATH).header(GATEWAY_HEADER, GATEWAY_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cities[0]").value("Bengaluru"))
                .andExpect(jsonPath("$.cities[1]").value("Chennai"))
                .andExpect(jsonPath("$.allergens[0]").value("milk"))
                .andExpect(jsonPath("$.allergens[1]").value("peanut"));
    }

    @Test
    void publicSearchAndMenuRejectDirectBearerRequests() throws Exception {
        mvc.perform(get(RESTAURANTS_PATH).header(HttpHeaders.AUTHORIZATION, "Bearer any.jwt.value"))
                .andExpect(status().isForbidden())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("GATEWAY_REQUIRED"));
        mvc.perform(get(RESTAURANTS_PATH + "/R001/menu"))
                .andExpect(status().isForbidden());
    }

    @Test
    void gatewayAccessAllowsPublicSearchWithoutUserBearer() throws Exception {
        mvc.perform(get(RESTAURANTS_PATH).header(GATEWAY_HEADER, GATEWAY_KEY))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$").isArray());
    }

    @Test
    void orderingKeyCannotBeUsedForPublicSearch() throws Exception {
        mvc.perform(get(RESTAURANTS_PATH).header(ORDERING_HEADER, ORDERING_KEY).header(GATEWAY_HEADER, ORDERING_KEY))
                .andExpect(status().isForbidden());
    }

    @Test
    void privateQuotesRequireOnlyTheOrderingKey() throws Exception {
        mvc.perform(quote(QUOTE_PATH).header(GATEWAY_HEADER, GATEWAY_KEY).header(ORDERING_HEADER, GATEWAY_KEY))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ORDERING_REQUIRED"));
        mvc.perform(quote(QUOTE_PATH).header(ORDERING_HEADER, ORDERING_KEY))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.dishes").isArray());
    }

    @Test
    void normalizedQuotePathStillRequiresTheOrderingKey() throws Exception {
        mvc.perform(quote(QUOTE_PATH + ";alias=anything").header(GATEWAY_HEADER, GATEWAY_KEY))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ORDERING_REQUIRED"));
    }

    @Test
    void duplicatedServiceKeyIsRejected() throws Exception {
        mvc.perform(get(RESTAURANTS_PATH).header(GATEWAY_HEADER, GATEWAY_KEY, GATEWAY_KEY))
                .andExpect(status().isForbidden());
        mvc.perform(quote(QUOTE_PATH).header(ORDERING_HEADER, ORDERING_KEY, ORDERING_KEY))
                .andExpect(status().isForbidden());
    }

    @Test
    void configuredKeysMustBeCanonicalAndDifferent() {
        var mapper = JsonMapper.builder().build();
        assertThatThrownBy(() -> new CatalogueAccessConfiguration("invalid", ORDERING_KEY, mapper))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("TWIGGY_CATALOGUE_GATEWAY_KEY");
        assertThatThrownBy(() -> new CatalogueAccessConfiguration(GATEWAY_KEY, ORDERING_KEY.replace("=", ""), mapper))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("TWIGGY_ORDERING_UPSTREAM_KEY");
        assertThatThrownBy(() -> new CatalogueAccessConfiguration(GATEWAY_KEY, GATEWAY_KEY, mapper))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("must be different");
    }

    private static MockHttpServletRequestBuilder quote(String path) {
        return post(path).contentType(MediaType.APPLICATION_JSON)
                .content("{\"dishIds\":[],\"excludeAllergens\":[]}");
    }

    private static String testKey(byte ending) {
        byte[] bytes = new byte[32];
        bytes[31] = ending;
        return Base64.getEncoder().encodeToString(bytes);
    }
}
