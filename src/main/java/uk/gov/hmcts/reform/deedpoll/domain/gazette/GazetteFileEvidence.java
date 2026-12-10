package uk.gov.hmcts.reform.deedpoll.domain.gazette;

/** Prepared-file evidence only; never workbook bytes or Notify upload tokens. */
public record GazetteFileEvidence(String kind, int caseCount, int byteSize, String sha256) {
    private static final java.util.Set<String> LEGACY_KINDS = java.util.Set.of("adult", "minor");

    public GazetteFileEvidence {
        if (!(LEGACY_KINDS.contains(kind) || GazetteGroup.fromKey(kind).isPresent()) || caseCount < 1 || byteSize < 1
            || byteSize > 2 * 1024 * 1024 || sha256 == null || !sha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Invalid Gazette file evidence");
        }
    }

    /** The evidence of one prepared workbook: its kind from its name, and its size and SHA-256 from its bytes. */
    public static GazetteFileEvidence of(GeneratedGazetteSpreadsheet file) {
        String kind = switch (file.filename()) {
            case "gazette-adult.xlsx" -> "adult";
            case "gazette-minor.xlsx" -> "minor";
            default -> GazetteGroup.fromFilename(file.filename()).map(GazetteGroup::key)
                .orElseThrow(() -> new IllegalArgumentException("Unexpected Gazette file"));
        };
        byte[] bytes = file.content();
        try {
            return new GazetteFileEvidence(kind, file.caseCount(), bytes.length,
                java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public String filename() {
        return "gazette-" + kind + ".xlsx";
    }
}
