package com.driftline.scan.analysis;

import java.util.Map;

/**
 * Generated SDK method to endpoint table for one vendor SDK version (research/sdk-endpoint-tables.md).
 * Keys are call chains without the client, e.g. {@code customers.create} or {@code chat.completions.create}.
 */
public record SdkTable(String vendor, String sdk, String sdkVersion, Map<String, Endpoint> methods) {
}
