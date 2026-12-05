package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import org.apache.poi.poifs.crypt.EncryptionInfo;
import org.apache.poi.poifs.crypt.EncryptionMode;
import org.apache.poi.poifs.crypt.Encryptor;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;

/**
 * Password-protects a finished workbook (Agile encryption) and makes the batch's password.
 *
 * <p>Encryption uses a random salt, so two encryptions of one workbook differ: the hash and the stored evidence are
 * of the encrypted bytes, and nothing may encrypt again after the hash is taken. The password is never logged, put in
 * a message or printed by {@code toString}.
 */
@Component
public class GazetteWorkbookProtection {

    /** Length of a batch password. */
    public static final int PASSWORD_LENGTH = 16;

    /**
     * No {@code 0 O 1 l I}, so a person can type what they read.
     */
    static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";

    private final SecureRandom random = new SecureRandom();

    /** A new random password for one batch. */
    public String newPassword() {
        StringBuilder password = new StringBuilder(PASSWORD_LENGTH);
        for (int index = 0; index < PASSWORD_LENGTH; index++) {
            password.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return password.toString();
    }

    /** The file with its bytes encrypted under the password; name and case count are unchanged. */
    public GeneratedGazetteSpreadsheet protect(GeneratedGazetteSpreadsheet file, String password) {
        if (password == null || password.isBlank()) {
            throw new IllegalArgumentException("A Gazette password is required.");
        }
        return new GeneratedGazetteSpreadsheet(file.filename(), file.caseCount(), encrypt(file.content(), password));
    }

    private static byte[] encrypt(byte[] plain, String password) {
        try (POIFSFileSystem container = new POIFSFileSystem();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            EncryptionInfo info = new EncryptionInfo(EncryptionMode.agile);
            Encryptor encryptor = info.getEncryptor();
            encryptor.confirmPassword(password);
            try (OutputStream data = encryptor.getDataStream(container)) {
                data.write(plain);
            }
            container.writeFilesystem(out);
            return out.toByteArray();
        } catch (IOException | GeneralSecurityException exception) {
            // The cause is dropped: nothing in it may carry the password.
            throw new IllegalStateException("Could not protect Gazette spreadsheet: "
                + exception.getClass().getSimpleName());
        }
    }
}
