package dev.acip.profile.application;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

import javax.imageio.ImageIO;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.springframework.stereotype.Component;

/**
 * Identifie un fichier téléversé par son contenu (jamais par son seul nom) et en lit le texte.
 * Les fichiers sont des données externes non fiables : formats limités, tailles bornées, aucun script exécuté.
 */
@Component
public class UploadReader {

	public static final int MAX_DOCUMENT_BYTES = 10 * 1024 * 1024;

	public static final int MAX_PHOTO_BYTES = 5 * 1024 * 1024;

	/** Au-delà, le texte est tronqué : un profil tient largement en dessous. */
	static final int MAX_TEXT_CHARS = 60_000;

	public enum FileType {

		PDF("application/pdf", "pdf"), DOCX("application/vnd.openxmlformats-officedocument.wordprocessingml.document",
				"docx"), TXT("text/plain; charset=utf-8", "txt"), JPEG("image/jpeg", "jpg"), PNG("image/png", "png");

		public final String mediaType;

		public final String extension;

		FileType(String mediaType, String extension) {
			this.mediaType = mediaType;
			this.extension = extension;
		}
	}

	public FileType detectDocument(String filename, byte[] content) {
		checkSize(content, MAX_DOCUMENT_BYTES);
		if (startsWith(content, "%PDF-".getBytes(StandardCharsets.US_ASCII))) {
			return FileType.PDF;
		}
		if (startsWith(content, new byte[] { 'P', 'K', 3, 4 })) {
			return FileType.DOCX;
		}
		if (lowerName(filename).endsWith(".txt") && isUtf8Text(content)) {
			return FileType.TXT;
		}
		throw new InvalidUploadException("Format non pris en charge : envoie un PDF, un DOCX ou un TXT (UTF-8).");
	}

	public FileType detectPhoto(byte[] content) {
		checkSize(content, MAX_PHOTO_BYTES);
		FileType type;
		if (startsWith(content, new byte[] { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF })) {
			type = FileType.JPEG;
		}
		else if (startsWith(content, new byte[] { (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A })) {
			type = FileType.PNG;
		}
		else {
			throw new InvalidUploadException("Photo non prise en charge : envoie un JPEG ou un PNG.");
		}
		BufferedImage image;
		try {
			image = ImageIO.read(new ByteArrayInputStream(content));
		}
		catch (IOException ex) {
			image = null;
		}
		if (image == null) {
			throw new InvalidUploadException("Image illisible.");
		}
		if (image.getWidth() < 100 || image.getHeight() < 100 || image.getWidth() > 8000
				|| image.getHeight() > 8000) {
			throw new InvalidUploadException("La photo doit mesurer entre 100 et 8000 pixels de côté.");
		}
		return type;
	}

	/** Texte brut du document, nettoyé. Lève InvalidUploadException si le fichier est illisible. */
	public String readText(FileType type, byte[] content) {
		String raw = switch (type) {
			case PDF -> readPdf(content);
			case DOCX -> readDocx(content);
			case TXT -> new String(content, StandardCharsets.UTF_8);
			default -> throw new IllegalArgumentException("Pas un document : " + type);
		};
		return clean(raw);
	}

	public static String clean(String raw) {
		String text = raw.replace("\r\n", "\n")
			.replace('\r', '\n')
			.replaceAll("[\\p{Cc}&&[^\\n\\t]]", "")
			.replaceAll("[ \\t\\x{00A0}]+", " ")
			.replaceAll(" *\\n *", "\n")
			.replaceAll("\\n{3,}", "\n\n")
			.strip();
		return text.length() > MAX_TEXT_CHARS ? text.substring(0, MAX_TEXT_CHARS) : text;
	}

	private static String readPdf(byte[] content) {
		try (PDDocument pdf = Loader.loadPDF(content)) {
			if (pdf.isEncrypted()) {
				throw new InvalidUploadException("PDF protégé : envoie une version sans mot de passe.");
			}
			return new PDFTextStripper().getText(pdf);
		}
		catch (IOException ex) {
			throw new InvalidUploadException("PDF illisible.");
		}
	}

	private static String readDocx(byte[] content) {
		try (XWPFDocument docx = new XWPFDocument(new ByteArrayInputStream(content));
				XWPFWordExtractor extractor = new XWPFWordExtractor(docx)) {
			return extractor.getText();
		}
		catch (IOException | RuntimeException ex) {
			throw new InvalidUploadException("Fichier Word illisible : seul le format DOCX est accepté.");
		}
	}

	private static void checkSize(byte[] content, int max) {
		if (content == null || content.length == 0) {
			throw new InvalidUploadException("Fichier vide.");
		}
		if (content.length > max) {
			throw new InvalidUploadException("Fichier trop volumineux (maximum %d Mo).".formatted(max / 1024 / 1024));
		}
	}

	private static boolean isUtf8Text(byte[] content) {
		try {
			String text = StandardCharsets.UTF_8.newDecoder()
				.onMalformedInput(CodingErrorAction.REPORT)
				.onUnmappableCharacter(CodingErrorAction.REPORT)
				.decode(ByteBuffer.wrap(content))
				.toString();
			return text.indexOf('\0') < 0;
		}
		catch (CharacterCodingException ex) {
			return false;
		}
	}

	private static boolean startsWith(byte[] content, byte[] prefix) {
		if (content.length < prefix.length) {
			return false;
		}
		for (int i = 0; i < prefix.length; i++) {
			if (content[i] != prefix[i]) {
				return false;
			}
		}
		return true;
	}

	private static String lowerName(String filename) {
		return filename == null ? "" : filename.toLowerCase(Locale.ROOT);
	}
}
