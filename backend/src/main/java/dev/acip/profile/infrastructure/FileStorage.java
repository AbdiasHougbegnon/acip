package dev.acip.profile.infrastructure;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Fichiers téléversés, rangés sur le disque local hors du dépôt Git (data/files par défaut).
 * Le nom stocké est un identifiant généré : le nom d'origine n'est jamais utilisé comme chemin.
 */
@Component
public class FileStorage {

	private final Path root;

	public FileStorage(@Value("${acip.storage.dir:../data/files}") String dir) {
		this.root = Path.of(dir).toAbsolutePath().normalize();
	}

	public void write(String storageName, byte[] content) {
		try {
			Files.createDirectories(this.root);
			Files.write(resolve(storageName), content, StandardOpenOption.CREATE_NEW);
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Écriture impossible du fichier téléversé", ex);
		}
	}

	public byte[] read(String storageName) {
		try {
			return Files.readAllBytes(resolve(storageName));
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Lecture impossible du fichier téléversé", ex);
		}
	}

	public void delete(String storageName) {
		try {
			Files.deleteIfExists(resolve(storageName));
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Suppression impossible du fichier téléversé", ex);
		}
	}

	private Path resolve(String storageName) {
		Path path = this.root.resolve(storageName).normalize();
		if (!path.getParent().equals(this.root)) {
			throw new IllegalArgumentException("Nom de fichier stocké invalide");
		}
		return path;
	}
}
