package voice.core.data.folders

public enum class FolderType {
  SingleFile,
  SingleFolder,
  Root,
  Author,

  // Voice finds the books itself, see FolderContent
  Auto,
}
