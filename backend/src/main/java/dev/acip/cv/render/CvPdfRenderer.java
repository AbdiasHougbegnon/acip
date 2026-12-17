package dev.acip.cv.render;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;

import dev.acip.cv.render.CvLines.Kind;
import dev.acip.cv.render.CvLines.Line;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import tools.jackson.databind.JsonNode;

import org.springframework.stereotype.Component;

/**
 * CV en PDF, une colonne, texte réel (extractible par un ATS), polices standard, photo facultative en haut à droite.
 * Les caractères que la police ne sait pas encoder sont remplacés par un équivalent simple au lieu de faire échouer
 * le rendu.
 */
@Component
public class CvPdfRenderer {

	private static final float MARGIN = 36;

	private static final float WIDTH = PDRectangle.A4.getWidth() - 2 * MARGIN;

	private final PDFont regular = new PDType1Font(Standard14Fonts.FontName.HELVETICA);

	private final PDFont bold = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);

	private final PDFont oblique = new PDType1Font(Standard14Fonts.FontName.HELVETICA_OBLIQUE);

	public byte[] render(JsonNode cv, byte[] photo, String title) {
		return render(CvLines.of(cv), photo, title);
	}

	/** Rend des lignes déjà construites : le CV ({@link CvLines}) ou la lettre ({@link LetterLines}). */
	public byte[] render(List<Line> lines, byte[] photo, String title) {
		try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
			PDDocumentInformation info = doc.getDocumentInformation();
			info.setTitle(title);
			info.setCreator("ACIP");
			Writer writer = new Writer(doc);
			if (photo != null) {
				PDImageXObject image = PDImageXObject.createFromByteArray(doc, photo, "photo");
				float h = 84;
				float w = h * image.getWidth() / image.getHeight();
				writer.stream.drawImage(image, PDRectangle.A4.getWidth() - MARGIN - w, writer.y - h + 14, w, h);
				writer.rightLimit = WIDTH - w - 12;
			}
			for (Line line : lines) {
				switch (line.kind()) {
					case NAME -> writer.text(line.text(), this.bold, 18, 0, 0);
					case PARAGRAPH -> writer.text(line.text(), this.regular, 10.5f, 0, 9);
					case TITLE -> writer.text(line.text(), this.bold, 11.5f, 0, 2);
					case CONTACT -> writer.text(line.text(), this.regular, 8.5f, 0, 1);
					case SECTION -> {
						writer.rightLimit = WIDTH;
						writer.space(6);
						writer.text(line.text().toUpperCase(java.util.Locale.ROOT), this.bold, 10.5f, 0, 2);
						writer.rule();
					}
					case ITEM_TITLE -> writer.text(line.text(), this.bold, 9.5f, 0, 3);
					case ITEM_META -> writer.text(line.text(), this.oblique, 8.5f, 0, 0);
					case BULLET -> writer.bullet(line.text(), this.regular, 9);
					case TEXT -> writer.text(line.text(), this.regular, 9, 0, 1);
				}
			}
			writer.stream.close();
			doc.save(out);
			return out.toByteArray();
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Rendu PDF impossible", ex);
		}
	}

	/** Remplace ce que la police standard ne sait pas encoder (WinAnsi) par un équivalent lisible. */
	static String encodable(String text, PDFont font) {
		StringBuilder out = new StringBuilder();
		text.codePoints().forEach(cp -> {
			String c = new String(Character.toChars(cp));
			try {
				font.encode(c);
				out.append(c);
			}
			catch (IOException | IllegalArgumentException ex) {
				out.append(switch (cp) {
					case 0x2010, 0x2011, 0x2012, 0x2212 -> "-";
					case 0x2264 -> "<=";
					case 0x2265 -> ">=";
					case 0x2192 -> "->";
					case 0x00A0, 0x202F, 0x2009 -> " ";
					default -> "";
				});
			}
		});
		return out.toString();
	}

	private final class Writer {

		final PDDocument doc;

		PDPageContentStream stream;

		float y;

		float rightLimit = WIDTH;

		Writer(PDDocument doc) throws IOException {
			this.doc = doc;
			newPage();
		}

		void newPage() throws IOException {
			if (this.stream != null) {
				this.stream.close();
			}
			PDPage page = new PDPage(PDRectangle.A4);
			this.doc.addPage(page);
			this.stream = new PDPageContentStream(this.doc, page);
			this.y = PDRectangle.A4.getHeight() - MARGIN;
		}

		void space(float points) throws IOException {
			this.y -= points;
			if (this.y < MARGIN) {
				newPage();
			}
		}

		void text(String raw, PDFont font, float size, float indent, float before) throws IOException {
			space(before);
			for (String line : wrap(encodable(raw, font), font, size, this.rightLimit - indent)) {
				space(size * 1.18f);
				write(line, font, size, MARGIN + indent);
			}
		}

		void bullet(String raw, PDFont font, float size) throws IOException {
			space(0.5f);
			List<String> lines = wrap(encodable(raw, font), font, size, this.rightLimit - 12);
			for (int i = 0; i < lines.size(); i++) {
				space(size * 1.18f);
				if (i == 0) {
					write("•", font, size, MARGIN + 2);
				}
				write(lines.get(i), font, size, MARGIN + 12);
			}
		}

		void rule() throws IOException {
			space(3);
			this.stream.setLineWidth(0.6f);
			this.stream.moveTo(MARGIN, this.y);
			this.stream.lineTo(MARGIN + WIDTH, this.y);
			this.stream.stroke();
			space(1);
		}

		private void write(String text, PDFont font, float size, float x) throws IOException {
			this.stream.beginText();
			this.stream.setFont(font, size);
			this.stream.newLineAtOffset(x, this.y);
			this.stream.showText(text);
			this.stream.endText();
		}
	}

	static List<String> wrap(String text, PDFont font, float size, float width) throws IOException {
		List<String> lines = new ArrayList<>();
		StringBuilder current = new StringBuilder();
		for (String word : text.split(" ")) {
			String candidate = current.isEmpty() ? word : current + " " + word;
			if (!current.isEmpty() && font.getStringWidth(candidate) / 1000 * size > width) {
				lines.add(current.toString());
				current = new StringBuilder(word);
			}
			else {
				current = new StringBuilder(candidate);
			}
		}
		if (!current.isEmpty()) {
			lines.add(current.toString());
		}
		return lines;
	}
}
