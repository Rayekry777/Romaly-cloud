package com.roamly.api.merchant;

/** Minimal merchant-resolved location boundary used by discovery. */
public record DiscoveryLocationReference(String cityCode, String districtCode) {}
