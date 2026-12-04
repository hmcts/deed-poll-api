package uk.gov.hmcts.reform.deedpoll.domain.documents;

import org.apache.poi.openxml4j.exceptions.InvalidFormatException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import uk.gov.hmcts.reform.deedpoll.domain.FieldError;
import uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

/** Interim content checks shared by upload and staging; not antivirus or a complete PDF parser. */
public final class UploadContentPolicy {
    public static final String MISMATCH =
        "The selected file's contents do not match its type. Upload a PDF, JPG, PNG, TIFF or DOCX file";
    public static final String ENCRYPTED = "The selected file is password-protected, so it cannot be uploaded";
    public static final String WORD_FORMAT = "The selected Word document is password-protected or in the old .doc "
        + "format. Remove the password or save it as .docx, then upload it again";
    public static final String ACTIVE_PDF =
        "The selected PDF contains scripts or attached files, so it cannot be uploaded";
    public static final String UNSAFE_WORD = "The selected Word document contains macros, embedded objects or links to "
        + "templates, so it cannot be uploaded";
    private static final Logger LOG = LoggerFactory.getLogger(UploadContentPolicy.class);
    private static final Set<String> ACTIVE_NAMES = Set.of("JavaScript", "JS", "Launch", "EmbeddedFile",
        "RichMedia", "XFA");

    private UploadContentPolicy() {
    }

    public static void verify(UploadedFile file) {
        byte[] bytes = file.content();
        if (bytes == null || bytes.length == 0 || bytes.length > UploadPolicy.MAX_UPLOAD_BYTES
            || !UploadPolicy.isAllowedUploadType(file.mimeType())) {
            refuse("unknown", MISMATCH);
        }
        switch (file.mimeType()) {
            case "application/pdf" -> {
                requirePrefix(bytes, "pdf", 37, 80, 68, 70, 45);
                verifyPdf(bytes);
            }
            case "image/jpeg" -> requirePrefix(bytes, "jpeg", 255, 216, 255);
            case "image/png" -> requirePrefix(bytes, "png", 137, 80, 78, 71, 13, 10, 26, 10);
            case "image/tiff" -> verifyTiff(bytes);
            case "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> verifyWord(bytes);
            default -> refuse("unknown", MISMATCH);
        }
    }

    private static void verifyTiff(byte[] bytes) {
        if (!startsWith(bytes, 73, 73, 42, 0) && !startsWith(bytes, 77, 77, 0, 42)) {
            refuse("tiff", MISMATCH);
        }
    }

    private static void verifyWord(byte[] bytes) {
        if (startsWith(bytes, 208, 207, 17, 224, 161, 177, 26, 225)) {
            // OLE also identifies legacy .doc: the signature alone cannot establish encryption.
            refuse("ole", WORD_FORMAT);
        }
        requirePrefix(bytes, "docx", 80, 75, 3, 4);
        try {
            DocxContentPolicy.verify(bytes);
        } catch (DocxContentPolicy.UnsafeContent rejected) {
            refuse("docx", UNSAFE_WORD);
        } catch (IOException | InvalidFormatException | RuntimeException rejected) {
            // Parser diagnostics can contain attacker-controlled package names. Do not log the exception.
            refuse("docx", MISMATCH);
        }
    }

    private static void verifyPdf(byte[] bytes) {
        // A tripwire only: compressed object streams can hide names. Decode PDF name escapes, but do not
        // decompress or execute anything. Bounded token storage avoids copying the whole upload into a String.
        byte[] name = new byte[32];
        int index = 0;
        while (index < bytes.length) {
            if (bytes[index] != '/') {
                index++;
                continue;
            }
            index = readPdfName(bytes, index + 1, name);
        }
    }

    /** Checks one name and returns the offset of its delimiter, which may start the next name. */
    private static int readPdfName(byte[] bytes, int start, byte[] name) {
        int end = start;
        int length = 0;
        while (end < bytes.length && !pdfDelimiter(bytes[end] & 255)) {
            int value = bytes[end] & 255;
            if (value == '#' && end + 2 < bytes.length) {
                int high = Character.digit((char) bytes[end + 1], 16);
                int low = Character.digit((char) bytes[end + 2], 16);
                if (high >= 0 && low >= 0) {
                    value = high * 16 + low;
                    end += 2;
                }
            }
            if (length < name.length) {
                name[length] = (byte) value;
            }
            length++;
            end++;
        }
        if (length <= name.length) {
            verifyPdfName(new String(name, 0, length, StandardCharsets.US_ASCII));
        }
        return end;
    }

    private static void verifyPdfName(String token) {
        if ("Encrypt".equals(token)) {
            refuse("pdf", ENCRYPTED);
        }
        if (ACTIVE_NAMES.contains(token)) {
            refuse("pdf", ACTIVE_PDF);
        }
    }

    private static boolean pdfDelimiter(int value) {
        return value == 0 || value == 9 || value == 10 || value == 12 || value == 13 || value == 32
            || "()<>[]{}/%".indexOf(value) >= 0;
    }

    private static void requirePrefix(byte[] bytes, String kind, int... prefix) {
        if (!startsWith(bytes, prefix)) {
            refuse(kind, MISMATCH);
        }
    }

    private static boolean startsWith(byte[] bytes, int... prefix) {
        if (bytes.length < prefix.length) {
            return false;
        }
        for (int index = 0; index < prefix.length; index++) {
            if ((bytes[index] & 255) != prefix[index]) {
                return false;
            }
        }
        return true;
    }

    private static void refuse(String kind, String message) {
        LOG.warn("Document content refused kind={}", kind);
        throw new InvalidInputError(message, List.of(new FieldError("file", message)));
    }
}
