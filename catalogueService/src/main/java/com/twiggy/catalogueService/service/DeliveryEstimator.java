package com.twiggy.catalogueService.service;

import java.math.BigDecimal;

import com.twiggy.catalogueService.model.Restaurant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class DeliveryEstimator {

    private static final double EARTH_RADIUS_KM = 6371.0;

    private final double travelSpeedKmh;

    DeliveryEstimator(@Value("${twiggy.delivery.travel-speed-kmh:20}") double travelSpeedKmh) {
        if (!Double.isFinite(travelSpeedKmh) || travelSpeedKmh <= 0) {
            throw new IllegalArgumentException("Delivery travel speed must be positive");
        }
        this.travelSpeedKmh = travelSpeedKmh;
    }

    Integer travelMinutes(BigDecimal lat, BigDecimal lng, Restaurant restaurant) {
        if (lat == null) {
            return null;
        }
        double fromLat = Math.toRadians(lat.doubleValue());
        double toLat = Math.toRadians(restaurant.getLatitude().doubleValue());
        double latDelta = toLat - fromLat;
        double lngDelta = Math.toRadians(restaurant.getLongitude().doubleValue() - lng.doubleValue());
        double a = Math.pow(Math.sin(latDelta / 2), 2)
                + Math.cos(fromLat) * Math.cos(toLat) * Math.pow(Math.sin(lngDelta / 2), 2);
        double distanceKm = 2 * EARTH_RADIUS_KM * Math.asin(Math.sqrt(Math.min(1, a)));
        return (int) Math.ceil(distanceKm * 60 / travelSpeedKmh);
    }
}
