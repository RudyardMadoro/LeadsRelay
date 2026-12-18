package com.leadsrelay.iam;

import com.google.i18n.phonenumbers.NumberParseException;
import com.google.i18n.phonenumbers.PhoneNumberUtil;
import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpStatus;

record RecipientPhone(String countryCode, String normalizedPhone, String error) {
    private static final PhoneNumberUtil NUMBERS = PhoneNumberUtil.getInstance();
    static final List<String> COUNTRIES = NUMBERS.getSupportedRegions().stream().sorted().toList();

    static RecipientPhone resolve(String phone, String contactCountry, String workspaceCountry, String selection) {
        String region = null;
        for (String candidate : new String[]{regionCode(contactCountry), workspaceCountry, selection}) {
            if (candidate==null || candidate.isBlank()) continue;
            if (COUNTRIES.contains(candidate.toUpperCase(Locale.ROOT))) {
                region = candidate.toUpperCase(Locale.ROOT);
                break;
            }
        }
        if (phone == null || phone.isBlank()) return new RecipientPhone(region, null, "Add a phone number to message this contact.");
        String raw = phone.trim().replaceFirst("^00", "+");
        if (!raw.startsWith("+") && region == null)
            return new RecipientPhone(null, null, "Choose the country for this local number or enter an international number with +.");
        if (raw.matches("\\+?[0-9() .\\-]+")) {
            try {
                var number = NUMBERS.parse(raw, region);
                if (!number.hasExtension() && NUMBERS.isValidNumber(number)) {
                    return new RecipientPhone(NUMBERS.getRegionCodeForNumber(number),
                        NUMBERS.format(number, PhoneNumberUtil.PhoneNumberFormat.E164), null);
                }
            } catch (NumberParseException ignored) {
                // Invalid user input. Never include the number or parser error in a log.
            }
        }
        return new RecipientPhone(region, null, "Check the phone number and country. Enter a valid number including the area code.");
    }

    // Form mappings can supply an ISO code, English country name or
    // international dialling code. Never guess a shared calling code.
    private static String regionCode(String country) {
        if (country==null || country.isBlank()) return null;
        String key=country.strip();
        if (key.length()==2 && COUNTRIES.contains(key.toUpperCase(Locale.ROOT))) return key;
        if (key.matches("[+]?[0-9]{1,3}")) {
            var regions=NUMBERS.getRegionCodesForCountryCode(Integer.parseInt(key));
            return regions.size()==1 ? regions.getFirst() : null;
        }
        return COUNTRIES.stream().filter(code->Locale.of("",code).getDisplayCountry(Locale.ENGLISH)
            .equalsIgnoreCase(key)).findFirst().orElse(null);
    }

    String participant() {
        if (error != null) throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PHONE", error);
        return normalizedPhone.substring(1);
    }
}
