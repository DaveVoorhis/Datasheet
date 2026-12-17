package org.reldb.datasheet.cell.engine.report;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Page/report header or footer band configuration supporting template tokens, dates, and page numbering.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ReportBand(
        @JsonProperty("visible") Boolean visible,
        @JsonProperty("title") String title,
        @JsonProperty("subtitle") String subtitle,
        @JsonProperty("leftText") String leftText,
        @JsonProperty("centerText") String centerText,
        @JsonProperty("rightText") String rightText,
        @JsonProperty("richContent") String richContent,
        @JsonProperty("showGeneratedDate") Boolean showGeneratedDate,
        @JsonProperty("showPageNumber") Boolean showPageNumber,
        @JsonProperty("showPageCount") Boolean showPageCount,
        @JsonProperty("showLogo") Boolean showLogo,
        @JsonProperty("backgroundColor") String backgroundColor,
        @JsonProperty("textColor") String textColor) {

    @JsonCreator
    public ReportBand {
        visible = visible == null ? Boolean.TRUE : visible;
        title = trimOrNull(title);
        subtitle = trimOrNull(subtitle);
        leftText = trimOrNull(leftText);
        centerText = trimOrNull(centerText);
        rightText = trimOrNull(rightText);
        richContent = (richContent == null || richContent.isBlank()) ? null : richContent;
        showGeneratedDate = showGeneratedDate == null ? Boolean.TRUE : showGeneratedDate;
        showPageNumber = showPageNumber == null ? Boolean.TRUE : showPageNumber;
        showPageCount = showPageCount == null ? Boolean.TRUE : showPageCount;
        showLogo = showLogo == null ? Boolean.FALSE : showLogo;
        backgroundColor = trimOrNull(backgroundColor);
        textColor = trimOrNull(textColor);
    }

    public static ReportBand defaultHeader() {
        return new ReportBand(
                Boolean.TRUE,
                "{{report.title}}",
                "{{report.subtitle}}",
                "{{datasource}} / {{table}}",
                null,
                "Generated {{date}}",
                null,
                Boolean.TRUE,
                Boolean.FALSE,
                Boolean.FALSE,
                Boolean.TRUE,
                null,
                null);
    }

    public static ReportBand defaultFooter() {
        return new ReportBand(
                Boolean.TRUE,
                null,
                null,
                "{{report.title}}",
                "Generated {{datetime}}",
                "Page {{page}} of {{pages}}",
                null,
                Boolean.TRUE,
                Boolean.TRUE,
                Boolean.TRUE,
                Boolean.FALSE,
                null,
                null);
    }

    @JsonIgnore
    public boolean isVisible() {
        return !Boolean.FALSE.equals(visible);
    }

    @JsonIgnore
    public boolean isShowGeneratedDate() {
        return !Boolean.FALSE.equals(showGeneratedDate);
    }

    @JsonIgnore
    public boolean isShowPageNumber() {
        return !Boolean.FALSE.equals(showPageNumber);
    }

    @JsonIgnore
    public boolean isShowPageCount() {
        return !Boolean.FALSE.equals(showPageCount);
    }

    @JsonIgnore
    public boolean isShowLogo() {
        return Boolean.TRUE.equals(showLogo);
    }

    private static String trimOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim();
    }
}
