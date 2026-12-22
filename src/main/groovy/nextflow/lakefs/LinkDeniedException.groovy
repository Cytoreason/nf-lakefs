package nextflow.lakefs

import groovy.transform.CompileStatic
import io.lakefs.clients.sdk.ApiException

import java.nio.file.AccessDeniedException

/**
 * lakeFS refused to link an object from outside the repository's storage (HTTP 401/403, e.g. the key lacks
 * {@code fs:ImportFromStorage} on {@code arn:lakefs:fs:::namespace/<address>}).
 *
 * The refusal is the answer of the lakeFS policy to "may this repository reference that storage": it is never turned
 * into a copy, which would put the data in the repository anyway.
 */
@CompileStatic
class LinkDeniedException extends AccessDeniedException {

    LinkDeniedException(String source, String target, ApiException cause) {
        super(source, target, message(cause))
        initCause(cause)
    }

    private static String message(ApiException cause) {
        final String reason = cause.responseBody ?: cause.message
        return "lakeFS refused the link (HTTP ${cause.code}): ${reason}".toString()
    }
}
