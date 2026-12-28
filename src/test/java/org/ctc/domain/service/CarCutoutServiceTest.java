package org.ctc.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.ctc.backup.lock.ImportLockService;
import org.ctc.domain.exception.BusinessRuleException;
import org.ctc.domain.model.CarImage;
import org.ctc.domain.model.CarImageKind;
import org.ctc.media.cutout.CutoutModel;
import org.ctc.media.job.MediaJobAbandonedException;
import org.ctc.media.job.MediaJobExecutor;
import org.ctc.testsupport.TestImages;
import org.ctc.testsupport.TestPngConverters;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CarCutoutServiceTest {

    @TempDir Path dir;

    @Test
    void givenRestoreDuringInference_whenCreateCutout_thenAbandonedWithoutSaving() throws Exception {
        // given
        var gallery = mock(CatalogImageService.class);
        var files = mock(FileStorageService.class);
        var model = mock(CutoutModel.class);
        var epoch = new PickSessionEpoch();
        var service = new CarCutoutService(gallery, files, model, new ImportLockService(), mock(MediaJobExecutor.class), epoch,
                TestPngConverters.toPng(image -> image));
        UUID car = UUID.randomUUID();
        Path studioFile = dir.resolve("studio.png");
        ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), "png", studioFile.toFile());
        var studio = new CarImage();
        studio.setId(UUID.randomUUID());
        studio.setImagePath("/uploads/car-images/x/studio.png");
        when(gallery.firstCarImage(car, CarImageKind.STUDIO)).thenReturn(Optional.of(studio));
        when(files.resolve(studio.getImagePath())).thenReturn(studioFile);
        when(model.cutout(any())).thenAnswer(call -> {
            epoch.afterRestore(null);
            return new BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB);
        });

        // when / then
        assertThatThrownBy(() -> service.createCutout(car)).isInstanceOf(MediaJobAbandonedException.class);
        verify(gallery, never()).applyAutoCutout(any(), anyString(), anyInt(), anyInt());
        verify(files, never()).storeBytes(anyString(), any(), anyString(), any());
    }

    @Test
    void givenWebpStudioImage_whenCreateCutout_thenModelReceivesTheConvertedImage() throws Exception {
        // given
        byte[] webp = TestImages.fixture("opaque.webp");
        var converted = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB), "png", converted);
        var gallery = mock(CatalogImageService.class);
        var files = mock(FileStorageService.class);
        var model = mock(CutoutModel.class);
        PngConverter converter = TestPngConverters.toPng(image -> Arrays.equals(image, webp) ? converted.toByteArray() : image);
        var service = new CarCutoutService(gallery, files, model, new ImportLockService(), mock(MediaJobExecutor.class),
                new PickSessionEpoch(), converter);
        UUID car = UUID.randomUUID();
        Path studioFile = Files.write(dir.resolve("studio.webp"), webp);
        var studio = new CarImage();
        studio.setId(UUID.randomUUID());
        studio.setImagePath("/uploads/car-images/x/studio.webp");
        when(gallery.firstCarImage(car, CarImageKind.STUDIO)).thenReturn(Optional.of(studio));
        when(files.resolve(studio.getImagePath())).thenReturn(studioFile);
        when(files.storeBytes(eq("car-images"), eq(car), eq("cutout.png"), any())).thenReturn("/uploads/car-images/x/cutout.png");
        when(model.cutout(any())).thenAnswer(call -> call.getArgument(0));

        // when
        boolean created = service.createCutout(car);

        // then
        assertThat(created).isTrue();
        verify(gallery).applyAutoCutout(car, "/uploads/car-images/x/cutout.png", 64, 48);
    }

    @Test
    void givenStoredStudioImageWithTooManyPixels_whenCreateCutout_thenRefusedBeforeDecoding() throws Exception {
        // given
        var gallery = mock(CatalogImageService.class);
        var files = mock(FileStorageService.class);
        var model = mock(CutoutModel.class);
        var service = new CarCutoutService(gallery, files, model, new ImportLockService(), mock(MediaJobExecutor.class), new PickSessionEpoch(),
                TestPngConverters.toPng(image -> {
                    throw new AssertionError("The image must not reach the converter");
                }));
        UUID car = UUID.randomUUID();
        var studio = new CarImage();
        studio.setImagePath("/uploads/car-images/x/studio.png");
        when(gallery.firstCarImage(car, CarImageKind.STUDIO)).thenReturn(Optional.of(studio));
        when(files.resolve(studio.getImagePath())).thenReturn(Files.write(dir.resolve("studio.png"), TestImages.pngWithoutPixels(8000, 5001)));

        // when / then
        assertThatThrownBy(() -> service.createCutout(car)).isInstanceOf(BusinessRuleException.class)
                .hasMessage("The studio image cannot be read for a cutout: The image is larger than 40 megapixels");
        verify(model, never()).cutout(any());
    }

    @Test
    void givenStudioImageThatCannotBeConverted_whenCreateCutout_thenTheMessageNamesItAndTheReason() throws Exception {
        // given
        var gallery = mock(CatalogImageService.class);
        var files = mock(FileStorageService.class);
        var service = new CarCutoutService(gallery, files, mock(CutoutModel.class), new ImportLockService(),
                mock(MediaJobExecutor.class), new PickSessionEpoch(), TestPngConverters.toPng(image -> {
                    throw new BusinessRuleException("The WEBP image is damaged");
                }));
        UUID car = UUID.randomUUID();
        var studio = new CarImage();
        studio.setImagePath("/uploads/car-images/x/studio.webp");
        when(gallery.firstCarImage(car, CarImageKind.STUDIO)).thenReturn(Optional.of(studio));
        when(files.resolve(studio.getImagePath())).thenReturn(Files.write(dir.resolve("studio.webp"), new byte[] {1}));

        // when / then
        assertThatThrownBy(() -> service.createCutout(car)).isInstanceOf(BusinessRuleException.class)
                .hasMessage("The studio image cannot be read for a cutout: The WEBP image is damaged");
        verify(files, never()).storeBytes(anyString(), any(), anyString(), any());
    }
}
