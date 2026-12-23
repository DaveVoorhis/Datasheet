package org.reldb.datasheet.tx;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import javax.transaction.xa.Xid;
import java.util.Base64;
import java.util.Objects;

/**
 * Durable JSON representation of an enlisted XA branch and its {@link Xid}
 * stored in the 2PC Write-Ahead Recovery Log (WAL).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record XaBranchRecord(
        String datasheetId,
        String datasourceId,
        int formatId,
        String globalTransactionIdBase64,
        String branchQualifierBase64,
        boolean readOnly,
        boolean prepared) {

    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    @JsonCreator
    public XaBranchRecord(
            @JsonProperty("datasheetId") String datasheetId,
            @JsonProperty("datasourceId") String datasourceId,
            @JsonProperty("formatId") int formatId,
            @JsonProperty("globalTransactionIdBase64") String globalTransactionIdBase64,
            @JsonProperty("branchQualifierBase64") String branchQualifierBase64,
            @JsonProperty("readOnly") boolean readOnly,
            @JsonProperty("prepared") boolean prepared) {
        this.datasheetId = (datasheetId == null || datasheetId.isBlank()) ? "default" : datasheetId.trim();
        this.datasourceId = Objects.requireNonNull(datasourceId, "datasourceId must not be null");
        this.formatId = formatId;
        this.globalTransactionIdBase64 = globalTransactionIdBase64;
        this.branchQualifierBase64 = branchQualifierBase64;
        this.readOnly = readOnly;
        this.prepared = prepared;
    }

    public static XaBranchRecord from(String datasourceId, Xid xid, boolean readOnly, boolean prepared) {
        return from("default", datasourceId, xid, readOnly, prepared);
    }

    public static XaBranchRecord from(String datasheetId, String datasourceId, Xid xid, boolean readOnly, boolean prepared) {
        Objects.requireNonNull(datasourceId, "datasourceId must not be null");
        Objects.requireNonNull(xid, "xid must not be null");
        return new XaBranchRecord(
                (datasheetId == null || datasheetId.isBlank()) ? "default" : datasheetId.trim(),
                datasourceId,
                xid.getFormatId(),
                ENCODER.encodeToString(xid.getGlobalTransactionId()),
                ENCODER.encodeToString(xid.getBranchQualifier()),
                readOnly,
                prepared);
    }

    public String branchKey() {
        return datasheetId + ":" + datasourceId;
    }

    public Xid toXid() {
        byte[] gtrid = globalTransactionIdBase64 == null ? new byte[0] : DECODER.decode(globalTransactionIdBase64);
        byte[] bqual = branchQualifierBase64 == null ? new byte[0] : DECODER.decode(branchQualifierBase64);
        return new TxBranchManager.SimpleXid(formatId, gtrid, bqual);
    }
}
