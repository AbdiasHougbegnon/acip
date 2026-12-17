package dev.acip.profile;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import javax.imageio.ImageIO;

import dev.acip.profile.application.InvalidUploadException;
import dev.acip.profile.application.UploadReader;
import dev.acip.profile.application.UploadReader.FileType;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Reconnaissance des fichiers par leur contenu et lecture du texte (PDF, DOCX, TXT). */
public class UploadReaderTests {

	private final UploadReader reader = new UploadReader();

	@Test
	void readsTextFromPdfDocxAndTxt() throws IOException {
		byte[] pdf = pdf("Experience chez Exemple SAS");
		assertThat(this.reader.detectDocument("cv.pdf", pdf)).isEqualTo(FileType.PDF);
		assertThat(this.reader.readText(FileType.PDF, pdf)).contains("Experience chez Exemple SAS");

		byte[] docx = docx("Formation : Master Informatique");
		assertThat(this.reader.detectDocument("parcours.docx", docx)).isEqualTo(FileType.DOCX);
		assertThat(this.reader.readText(FileType.DOCX, docx)).contains("Master Informatique");

		byte[] txt = "Compétences : Java,\r\n\r\n\r\n   Spring Boot".getBytes(StandardCharsets.UTF_8);
		assertThat(this.reader.detectDocument("profil.txt", txt)).isEqualTo(FileType.TXT);
		assertThat(this.reader.readText(FileType.TXT, txt)).isEqualTo("Compétences : Java,\n\nSpring Boot");
	}

	@Test
	void identifiesFilesByContentNotByName() throws IOException {
		assertThatThrownBy(() -> this.reader.detectDocument("cv.pdf", "pas un pdf".getBytes(StandardCharsets.UTF_8)))
			.isInstanceOf(InvalidUploadException.class);
		assertThatThrownBy(() -> this.reader.detectDocument("script.exe", new byte[] { 'M', 'Z', 0, 0 }))
			.isInstanceOf(InvalidUploadException.class);
		assertThatThrownBy(() -> this.reader.detectDocument("vide.txt", new byte[0]))
			.isInstanceOf(InvalidUploadException.class);
		assertThat(this.reader.detectDocument("nom-trompeur.txt", pdf("x"))).isEqualTo(FileType.PDF);
	}

	@Test
	void acceptsOnlyRealPhotosOfReasonableSize() throws IOException {
		assertThat(this.reader.detectPhoto(png(200, 260))).isEqualTo(FileType.PNG);
		assertThatThrownBy(() -> this.reader.detectPhoto(png(20, 20))).isInstanceOf(InvalidUploadException.class);
		assertThatThrownBy(() -> this.reader.detectPhoto(pdf("x"))).isInstanceOf(InvalidUploadException.class);
	}

	@Test
	void rejectsOversizedDocuments() {
		byte[] big = new byte[UploadReader.MAX_DOCUMENT_BYTES + 1];
		big[0] = '%';
		assertThatThrownBy(() -> this.reader.detectDocument("gros.pdf", big))
			.isInstanceOf(InvalidUploadException.class)
			.hasMessageContaining("10 Mo");
	}

	static byte[] pdf(String text) throws IOException {
		try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
			PDPage page = new PDPage();
			doc.addPage(page);
			try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
				content.beginText();
				content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
				content.newLineAtOffset(50, 700);
				content.showText(text);
				content.endText();
			}
			doc.save(out);
			return out.toByteArray();
		}
	}

	static byte[] docx(String text) throws IOException {
		try (XWPFDocument doc = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
			doc.createParagraph().createRun().setText(text);
			doc.write(out);
			return out.toByteArray();
		}
	}

	public static byte[] png(int width, int height) throws IOException {
		BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		ImageIO.write(image, "png", out);
		return out.toByteArray();
	}
}
