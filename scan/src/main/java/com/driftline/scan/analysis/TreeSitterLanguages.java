package com.driftline.scan.analysis;

import io.github.treesitter.jtreesitter.Language;
import java.lang.foreign.Arena;
import java.lang.foreign.SymbolLookup;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The TypeScript grammars, loaded once from the native libraries built by scripts/build-tree-sitter.sh
 * (decisions/0027). The tree-sitter core itself is found on {@code java.library.path}.
 */
public final class TreeSitterLanguages {

	private final Language typescript;
	private final Language tsx;

	public TreeSitterLanguages(Path libraryDir) {
		this.typescript = load(libraryDir, "typescript");
		this.tsx = load(libraryDir, "tsx");
	}

	public static TreeSitterLanguages fromSystemProperty() {
		String dir = System.getProperty("driftline.tree-sitter.dir");
		if (dir == null || dir.isBlank()) {
			throw new IllegalStateException("Set driftline.tree-sitter.dir to the folder with the tree-sitter libraries");
		}
		return new TreeSitterLanguages(Path.of(dir));
	}

	private static Language load(Path dir, String dialect) {
		Path library = dir.resolve("libtree-sitter-" + dialect + ".so");
		if (!Files.isRegularFile(library)) {
			throw new IllegalStateException(library + " not found. Run scripts/build-tree-sitter.sh");
		}
		return Language.load(SymbolLookup.libraryLookup(library, Arena.global()), "tree_sitter_" + dialect);
	}

	/** JSX needs the tsx dialect. Plain TypeScript and JavaScript parse with the typescript dialect. */
	public Language forFile(String fileName) {
		return fileName.endsWith(".tsx") || fileName.endsWith(".jsx") ? tsx : typescript;
	}
}
