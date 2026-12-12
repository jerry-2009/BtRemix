package com.Fusion.Btremix.tools.btxc

/** Source file position recorded by the compiler for human-readable diagnostics. */
data class SourceSpan(
    val file: String,
    val line: Int,
    val column: Int,
) {
    override fun toString(): String = "$file:$line:$column"
}

/** Exception thrown when `.btdsl.json5` parsing, expansion, lowering, or linting fails. */
class BtxcException(
    message: String,
    val span: SourceSpan? = null,
    cause: Throwable? = null,
) : IllegalArgumentException(
    if (span != null) "$span: $message" else message,
    cause,
)
