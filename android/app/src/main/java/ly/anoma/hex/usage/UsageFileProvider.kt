package ly.anoma.hex.usage

import androidx.core.content.FileProvider

/**
 * FileProvider for the local usage export. It has its own class name on purpose: Android keeps content
 * providers by component name, so declaring androidx.core.content.FileProvider twice (the words export
 * uses it too) made the `usage` authority resolve to the words provider and broke sharing: no app could
 * open the ZIP.
 */
class UsageFileProvider : FileProvider()
