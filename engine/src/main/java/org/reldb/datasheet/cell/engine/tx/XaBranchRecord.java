package org.reldb.datasheet.cell.engine.tx;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import javax.transaction.xa.Xid;
import java.util.Base64;
import java.util.Objects;

/**
 * Durable JSON representation of an enlisted XA branch and its {@link Xid}
 * stored in the 2PC Write-Ahead Recovery Log (WAL).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record XaBranchRecord(
        String datasourceId,
        int formatId,
        String globalTransactionIdBase64,
        String branchQualifierBase64,
        boolean readOnly,
        boolean prepared) {

    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    public static XaBranchRecord from(String datasourceId, Xid xid, boolean readOnly, boolean prepared) {
        Objects.requireNonNull(datasourceId, "datasourceId must not be null");
        Objects.requireNonNull(xid, "xid must not be null");
        return new XaBranchRecord(
                datasourceId,
                xid.getFormatId(),
                ENCODER.encodeToString(xid.getGlobalTransactionId()),
                ENCODER.encodeToString(xid.getBranchQualifier()),
                readOnly,
                prepared);
    }

    public Xid toXid() {
        byte[] gtrid = globalTransactionIdBase64 == null ? new byte[0] : DECODER.decode(globalTransactionIdBase64);
        byte[] bqual = branchQualifierBase64 == null ? new byte[0] : DECODER.decode(branchQualifierBase64);
        return new TxBranchManager.SimpleXid(formatId, gtrid, bqual);
    }
}
