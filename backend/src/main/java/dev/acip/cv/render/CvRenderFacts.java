package dev.acip.cv.render;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.Map;

import dev.acip.profile.application.ProfileDocumentService;
import dev.acip.profile.application.ProfileExceptions;
import dev.acip.profile.domain.ProfileDocument;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFFooter;
import org.apache.poi.xwpf.usermodel.XWPFHeader;
import tools.jackson.databind.JsonNode;

import org.springframework.stereotype.Component;

/**
 * Ce qu'un ATS verrait des fichiers réellement produits : texte extrait du PDF et du DOCX, nombre de pages, texte
 * placé en en-tête ou pied de page, tableaux. Le rendu se fait avec la photo active, comme pour l'envoi.
 */
@Component
public class CvRenderFacts {

	private final CvPdfRenderer pdf;

	private final CvDocxRenderer docx;

	private final ProfileDocumentService documents;

	private final CvFit fit;

	public CvRenderFacts(CvPdfRenderer pdf, CvDocxRenderer docx, ProfileDocumentService documents, CvFit fit) {
		this.pdf = pdf;
		this.docx = docx;
		this.documents = documents;
		this.fit = fit;
	}

	/** Le CV ajusté sur une page, rendu avec la photo active comme pour l'envoi. */
	public JsonNode fitted(JsonNode cv) {
		return this.fit.fit(cv, photo().bytes());
	}

	private record Photo(byte[] bytes, boolean png) {
	}

	private Photo photo() {
		try {
			ProfileDocument active = this.documents.activePhoto();
			return new Photo(this.documents.content(active), active.mediaType().contains("png"));
		}
		catch (ProfileExceptions.DocumentNotFound ex) {
			return new Photo(null, false); // pas de photo : le CV est rendu sans
		}
	}

	public Map<String, Object> of(JsonNode cv) {
		Photo picture = photo();
		byte[] photo = picture.bytes();
		boolean png = picture.png();
		Map<String, Object> facts = new LinkedHashMap<>();
		try (PDDocument doc = Loader.loadPDF(this.pdf.render(cv, photo, "CV"))) {
			facts.put("pdfPages", doc.getNumberOfPages());
			facts.put("pdfText", new PDFTextStripper().getText(doc));
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Lecture du PDF rendu impossible", ex);
		}
		try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(this.docx.render(cv, photo, png, "CV")));
				XWPFWordExtractor extractor = new XWPFWordExtractor(doc)) {
			int headerFooter = doc.getHeaderList().stream().map(XWPFHeader::getText).mapToInt(String::length).sum()
					+ doc.getFooterList().stream().map(XWPFFooter::getText).mapToInt(String::length).sum();
			facts.put("docxText", extractor.getText());
			facts.put("docxHeaderFooterChars", headerFooter);
			facts.put("docxTables", doc.getTables().size());
			facts.put("withPhoto", photo != null);
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Lecture du DOCX rendu impossible", ex);
		}
		return facts;
	}
}
