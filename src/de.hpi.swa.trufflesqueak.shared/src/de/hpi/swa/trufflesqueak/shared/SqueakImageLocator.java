/*
 * Copyright (c) 2017-2027 Software Architecture Group, Hasso Plattner Institute
 * Copyright (c) 2021-2027 Oracle and/or its affiliates
 *
 * Licensed under the MIT License.
 */
package de.hpi.swa.trufflesqueak.shared;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.Serial;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.NoSuchElementException;
import java.util.Scanner;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.graalvm.home.HomeFinder;

public final class SqueakImageLocator {
    /** Signals a problem that the user can solve; the message is meant to be shown to the user. */
    public static final class ImageNotAvailableException extends RuntimeException {
        @Serial private static final long serialVersionUID = 1L;

        private ImageNotAvailableException(final String message) {
            super(message);
        }
    }

    /* Ensures that TruffleSqueak's resources directory exists and returns path to image file. */
    public static String findImage(final String userImage) {
        return findImage(userImage, null, false);
    }

    public static String findImage(final String userImage, final String imageKey, final boolean isQuiet) {
        if (userImage != null) {
            return userImage;
        }
        final File resourcesDirectory = findResourcesDirectory();
        try {
            ensureDirectory(resourcesDirectory);
            final String imageFile = findImageFile(resourcesDirectory);
            if (imageFile != null && imageKey == null) {
                return imageFile;
            } else {
                final SqueakLanguageConfig.SupportedImage[] supportedImages = SqueakLanguageConfig.SUPPORTED_IMAGES;
                final PrintStream out = System.out; // ignore checkstyle
                final SqueakLanguageConfig.SupportedImage selectedEntry;
                if (imageKey != null) {
                    selectedEntry = isDirectDownloadUrl(imageKey) ? SqueakLanguageConfig.SupportedImage.url(imageKey) : findSupportedImage(supportedImages, imageKey);
                } else if (isQuiet) {
                    selectedEntry = supportedImages[0];
                } else {
                    selectedEntry = supportedImages[askUserToChooseImage(supportedImages, out)];
                }
                final String downloadUrl = selectedEntry.url();
                final String cacheName = sha256(downloadUrl);
                final Path cachePath = resourcesDirectory.toPath().resolve(cacheName);
                if (Files.exists(cachePath)) {
                    final Path cachedImage = resourcesDirectory.toPath().resolve(Files.readString(cachePath, StandardCharsets.UTF_8));
                    if (!Files.exists(cachedImage)) {
                        throw new ImageNotAvailableException("Cached image not found at: " + cachedImage);
                    }
                    return cachedImage.toString();
                } else {
                    final String downloadText = "[trufflesqueak] Downloading " + selectedEntry.name() + "... ";
                    if (!isQuiet) {
                        out.printf(downloadText);
                    }
                    final Path downloadedImage = downloadAndUnzip(downloadUrl, selectedEntry.subdirectory(), resourcesDirectory, isQuiet, downloadText, out);
                    Files.writeString(cachePath, resourcesDirectory.toPath().relativize(downloadedImage).toString(), StandardCharsets.UTF_8);
                    return downloadedImage.toString();
                }
            }
        } catch (final IOException e) {
            throw new RuntimeException(e);
        }
    }

    private static String sha256(final String input) {
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            final byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static int askUserToChooseImage(final SqueakLanguageConfig.SupportedImage[] supportedImages, final PrintStream out) {
        int selection;
        final Scanner userInput = new Scanner(System.in);
        for (int i = 0; i < supportedImages.length; i++) {
            out.printf("%s) %s%n", i + 1, supportedImages[i].name());
        }
        out.print("Choose Smalltalk image: ");
        selection = -1;
        try {
            selection = userInput.nextInt() - 1;
        } catch (final NoSuchElementException e) {
            // ignore
        }
        if (!(0 <= selection && selection < supportedImages.length)) {
            throw new ImageNotAvailableException("Invalid selection. Please try again.");
        }
        return selection;
    }

    static SqueakLanguageConfig.SupportedImage findSupportedImage(final SqueakLanguageConfig.SupportedImage[] supportedImages, final String imageKey) {
        for (final SqueakLanguageConfig.SupportedImage supportedImage : supportedImages) {
            if (supportedImage.id().equals(imageKey)) {
                return supportedImage;
            }
        }
        final StringBuilder availableKeys = new StringBuilder();
        for (int i = 0; i < supportedImages.length; i++) {
            if (i > 0) {
                availableKeys.append(", ");
            }
            availableKeys.append(supportedImages[i].id());
        }
        throw new ImageNotAvailableException("Not an URL and unknown image key '" + imageKey + "'. Available keys: " + availableKeys);
    }

    static boolean isDirectDownloadUrl(final String imageKey) {
        final boolean isUrl = imageKey.startsWith("https://");
        if (!imageKey.endsWith(".zip") && isUrl) {
            throw new ImageNotAvailableException("Direct download URLs must point to a zip file containing the .image file.");
        }
        return isUrl;
    }

    private static String findImageFile(final File resourcesDirectory) {
        final String[] imageFiles = resourcesDirectory.list((dir, name) -> dir.equals(resourcesDirectory) && name.endsWith(".image"));
        if (imageFiles != null && imageFiles.length > 0) {
            /* Sort imageFiles alphabetically and return the last. */
            Arrays.sort(imageFiles);
            return resourcesDirectory.toPath().resolve(imageFiles[imageFiles.length - 1]).toString();
        } else {
            return null;
        }
    }

    private static File findResourcesDirectory() {
        final Path languageHome = HomeFinder.getInstance().getLanguageHomes().get(SqueakLanguageConfig.ID);
        if (languageHome == null) {
            throw new ImageNotAvailableException("Unable to locate TruffleSqueak's language home.");
        }
        return languageHome.resolve("resources").toFile();
    }

    private static Path downloadAndUnzip(final String url, final String subdirectory, final File destDirectory, final boolean isQuiet, final String downloadText, final PrintStream out)
                    throws IOException {
        final ImageDownloadSupport.DownloadStream download = ImageDownloadSupport.openStream(URI.create(url));

        // Suppress the progress if the user requested quiet mode, or if there is no console or running on CI.
        final boolean disableProgress = isQuiet || System.console() == null || Boolean.parseBoolean(System.getenv("CI"));

        try (BufferedInputStream bis = download.stream(); InputStream is = disableProgress ? bis : new ProgressTrackingInputStream(bis, download.contentLength(), downloadText, out)) {
            return unzip(is, subdirectory, destDirectory);
        } finally {
            if (!isQuiet) {
                if (disableProgress) {
                    out.printf("done!%n");
                } else {
                    out.printf("\r%sdone!          %n", downloadText);
                }
            }
        }
    }

    /**
     * Extracts the zip file into {@code destDirectory} and returns the path to the extracted image
     * file. If {@code subdirectory} is not {@code null}, only the files directly in that directory
     * are extracted (into {@code destDirectory}); everything else in the zip file, including nested
     * directories, is skipped.
     */
    static Path unzip(final InputStream bis, final String subdirectory, final File destDirectory) throws IOException {
        Path extractedImage = null;
        try (ZipInputStream zis = new ZipInputStream(bis)) {
            ZipEntry zipEntry;
            while ((zipEntry = zis.getNextEntry()) != null) {
                final String entryName;
                if (subdirectory == null) {
                    entryName = zipEntry.getName();
                } else if (zipEntry.getName().startsWith(subdirectory) && !zipEntry.isDirectory() && zipEntry.getName().indexOf('/', subdirectory.length()) < 0) {
                    entryName = zipEntry.getName().substring(subdirectory.length());
                } else {
                    continue; // not a file directly in subdirectory
                }
                final File destFile = new File(destDirectory, entryName);
                // https://snyk.io/research/zip-slip-vulnerability
                if (!destFile.getCanonicalPath().startsWith(destDirectory.getCanonicalPath() + File.separator)) {
                    throw new IOException("Zip entry is outside of the dest dir: " + zipEntry.getName());
                }
                if (zipEntry.isDirectory()) {
                    ensureDirectory(destFile);
                } else {
                    ensureDirectory(destFile.getParentFile());
                    try (OutputStream fos = Files.newOutputStream(destFile.toPath())) {
                        zis.transferTo(fos);
                    }
                    if (entryName.endsWith(".image")) {
                        extractedImage = destFile.toPath();
                    }
                }
            }
        }
        if (extractedImage == null) {
            throw new IOException("No .image file found in zip file" + (subdirectory == null ? "" : " (subdirectory: " + subdirectory + ")"));
        }
        return extractedImage;
    }

    private static void ensureDirectory(final File directory) throws IOException {
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("Failed to create directory " + directory);
        }
    }

    private static class ProgressTrackingInputStream extends FilterInputStream {
        private long totalBytesRead;
        private final long contentLength;
        private final PrintStream out;
        private final String downloadText;

        private int lastPercent = -1;
        private long lastPrintedMegabytes;

        protected ProgressTrackingInputStream(final InputStream in, final long contentLength, final String downloadText, final PrintStream out) {
            super(in);
            this.contentLength = contentLength;
            this.downloadText = downloadText;
            this.out = out;
        }

        @Override
        public int read(final byte[] b, final int off, final int len) throws IOException {
            final int bytesRead = super.read(b, off, len);
            if (bytesRead != -1) {
                trackProgress(bytesRead);
            }
            return bytesRead;
        }

        @Override
        public int read() throws IOException {
            final int byteRead = super.read();
            if (byteRead != -1) {
                trackProgress(1);
            }
            return byteRead;
        }

        private void trackProgress(final int bytesRead) {
            totalBytesRead += bytesRead;

            if (contentLength > 0) {
                final int percent = (int) ((totalBytesRead * 100) / contentLength);
                if (percent > lastPercent) {
                    lastPercent = percent;
                    out.printf("\r%s%s%%", downloadText, percent);
                }
            } else {
                // Fallback if the server uses chunked transfer encoding without a Content-Length
                final long currentMegabytes = totalBytesRead / (1024 * 1024);
                if (currentMegabytes > lastPrintedMegabytes) {
                    lastPrintedMegabytes = currentMegabytes;
                    out.printf("\r%s%sMiB", downloadText, currentMegabytes);
                }
            }
        }
    }
}
