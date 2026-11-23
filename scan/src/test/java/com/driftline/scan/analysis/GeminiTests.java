package com.driftline.scan.analysis;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Gemini (decisions/0029): URLs, the @google/genai SDK through the shipped table, and model names. */
class GeminiTests {

	static FileAnalyzer analyzer;

	@BeforeAll
	static void setUp() {
		SdkCatalog catalog = SdkCatalog.load("sdk");
		// Paths as the v1beta Discovery document writes them.
		analyzer = new FileAnalyzer(TreeSitterLanguages.fromSystemProperty(), catalog.profiles(), catalog.tables(),
				Map.of("gemini", List.of("/v1beta/models/{modelsId}:generateContent",
						"/v1beta/models/{modelsId}:countTokens", "/v1beta/cachedContents")));
	}

	private static List<String> found(String file, String source) {
		return analyzer.analyze(file, source).stream()
			.map(h -> h.line() + " " + h.kind() + " " + h.vendor() + " "
					+ (h.kind().equals("model") ? h.model() : h.httpMethod() + " " + h.path()))
			.toList();
	}

	@Test
	void aRestCallWithTheModelInAnEnvironmentVariableAndALiteralFallback() {
		// The shape pulsedesk uses (a Supabase edge function calling the REST API).
		assertThat(found("supabase/functions/ai/index.ts", """
				const GEMINI_MODEL = Deno.env.get('GEMINI_MODEL') ?? 'gemini-2.5-flash';
				const res = await fetch(
				  `https://generativelanguage.googleapis.com/v1beta/models/${GEMINI_MODEL}:generateContent?key=${key}`,
				  { method: 'POST', body: JSON.stringify(body) });
				""")).containsExactlyInAnyOrder(
				"1 model gemini gemini-2.5-flash",
				"3 url gemini POST /v1beta/models/{modelsId}:generateContent");
	}

	@Test
	void theCurrentSdkAndTheModelItNames() {
		assertThat(found("ai.ts", """
				import { GoogleGenAI } from '@google/genai';
				const ai = new GoogleGenAI({ apiKey: process.env.GEMINI_API_KEY });
				export async function ask(prompt: string) {
				  const tokens = await ai.models.countTokens({ model: 'models/gemini-2.0-flash', contents: prompt });
				  return ai.models.generateContent({ model: 'gemini-2.0-flash', contents: prompt });
				}
				""")).containsExactlyInAnyOrder(
				"4 sdk gemini POST /v1beta/models/{modelsId}:countTokens",
				"4 model gemini gemini-2.0-flash",
				"5 sdk gemini POST /v1beta/models/{modelsId}:generateContent",
				"5 model gemini gemini-2.0-flash");
	}

	@Test
	void modelLikeStringsInFilesThatDoNotUseGeminiAreNotRecorded() {
		assertThat(found("config.ts", """
				export const options = ['gemini-2.5-flash', 'gpt-5'];
				export const label = `gemini-${version}`;
				""")).isEmpty();
	}
}
