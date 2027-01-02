package org.lolobored.banktivitysync.utils;

import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.Collection;
import org.apache.commons.io.FileUtils;

public class FileUtility {

  public static String getDownloadedFilename(File downloads, int waitTime)
      throws IOException, InterruptedException {
    /** List resulting files in the download directory */
    Collection<File> files = null;
    long initialTime = System.currentTimeMillis();
    while (files == null || files.size() == 0) {
      files =
          org.apache.commons.io.FileUtils.listFiles(downloads, new String[] {"csv", "xls"}, false);
      long elapsedMilliSeconds = System.currentTimeMillis() - initialTime;
      if (waitTime * 1000 - elapsedMilliSeconds < 0) {
        throw new IOException("No csv or xsl file was downloaded in " + waitTime + " sec");
      }
      Thread.sleep(500);
    }

    if (files.size() != 1) {
      throw new IOException(
          "Only one csv or xsl file was supposed to be in the directory but instead ["
              + files.size()
              + "] were found");
    }

    return files.toArray(new File[0])[0].getName();
  }

  public static String readDownloadedFile(File downloads, int waitTime)
      throws IOException, InterruptedException {
    return readDownloadedFile(downloads, waitTime, Charset.defaultCharset());
  }

  public static String readDownloadedFile(File downloads, int waitTime, Charset charset)
      throws IOException, InterruptedException {
    String fileName = getDownloadedFilename(downloads, waitTime);
    File toRead = new File(downloads.getAbsolutePath() + "/" + fileName);

    String content = FileUtils.readFileToString(toRead, charset);
    toRead.delete();
    return content;
  }
}
