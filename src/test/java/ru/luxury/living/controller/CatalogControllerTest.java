package ru.luxury.living.controller;

import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import ru.luxury.living.model.Brand;
import ru.luxury.living.model.Category;
import ru.luxury.living.model.Product;
import ru.luxury.living.model.Type;
import ru.luxury.living.repository.BrandRepository;
import ru.luxury.living.repository.CategoryRepository;
import ru.luxury.living.repository.ProductRepository;
import ru.luxury.living.repository.TypeRepository;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.AdditionalAnswers.returnsFirstArg;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CatalogControllerTest {
    private final BrandRepository brands = mock(BrandRepository.class);
    private final CategoryRepository categories = mock(CategoryRepository.class);
    private final TypeRepository types = mock(TypeRepository.class);
    private final ProductRepository products = mock(ProductRepository.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(
            new CatalogController(brands, categories, types, products)).build();

    @ParameterizedTest
    @ValueSource(strings = {"#,##0", "#,##0.00"})
    void postImportsNewTypeAndPreservesNumericAndTextArticlesAcrossEmptyRows(String numericFormat) throws Exception {
        when(brands.save(any(Brand.class))).then(returnsFirstArg());
        when(categories.save(any(Category.class))).then(returnsFirstArg());
        when(types.save(any(Type.class))).then(returnsFirstArg());

        mvc.perform(multipart("/catalog").file(catalogFile(numericFormat))).andExpect(status().isOk());

        ArgumentCaptor<Product> saved = ArgumentCaptor.forClass(Product.class);
        verify(products, times(2)).save(saved.capture());
        List<Product> rows = saved.getAllValues();
        Product first = rows.get(0);
        assertEquals("2817041", first.getArticle());
        assertEquals("Блюда", first.getType().getTitle());
        assertEquals("Сервировка", first.getCategories().iterator().next().getTitle());
        assertEquals("Bernardaud", first.getBrand().getTitle());
        assertEquals(first.getCategories(), first.getBrand().getCategory());
        assertTrue(first.getInStock());
        assertEquals(0L, first.getPrice());
        assertEquals("001,234", rows.get(1).getArticle());
        assertNull(rows.get(1).getType());
    }

    @Test
    void putSkipsRequestedDataRowsAndReusesReferenceData() throws Exception {
        Brand brand = new Brand().setTitle("Bernardaud");
        Category category = new Category().setTitle("Сервировка");
        when(brands.findByTitleIgnoreCase(brand.getTitle())).thenReturn(Optional.of(brand));
        when(categories.findByTitleIgnoreCase(category.getTitle())).thenReturn(Optional.of(category));

        mvc.perform(multipart(HttpMethod.PUT, "/catalog").file(catalogFile("#,##0")).param("line", "1"))
                .andExpect(status().isOk());

        ArgumentCaptor<Product> saved = ArgumentCaptor.forClass(Product.class);
        verify(products).save(saved.capture());
        assertEquals("001,234", saved.getValue().getArticle());
        assertSame(brand, saved.getValue().getBrand());
        assertTrue(saved.getValue().getCategories().contains(category));
        verifyNoInteractions(types);
    }

    @Test
    void repeatedUploadsSkipKnownArticlesAndKeepEveryRowWithoutAnArticle() throws Exception {
        Set<String> storedArticles = new HashSet<>(Set.of("2817041"));
        List<String> importedTitles = new ArrayList<>();
        when(products.existsByCatalogArticle(anyString())).thenAnswer(call ->
                storedArticles.contains(call.getArgument(0, String.class).trim()));
        when(products.save(any(Product.class))).thenAnswer(call -> {
            Product product = call.getArgument(0);
            importedTitles.add(product.getTitle());
            if (product.getArticle() != null) {
                storedArticles.add(product.getArticle().trim());
            }
            return product;
        });
        when(brands.save(any(Brand.class))).then(returnsFirstArg());
        when(categories.save(any(Category.class))).then(returnsFirstArg());
        MockMultipartFile file = catalogFile("#,##0", " 001,234 ", null, "   ");

        mvc.perform(multipart("/catalog").file(file)).andExpect(status().isOk());
        assertEquals(List.of("Чаша", "Товар 2", "Товар 3"), importedTitles);

        importedTitles.clear();
        mvc.perform(multipart(HttpMethod.PUT, "/catalog").file(file)).andExpect(status().isOk());
        assertEquals(List.of("Товар 2", "Товар 3"), importedTitles);
        verify(products, never()).existsByCatalogArticle(argThat(article -> article == null || article.isBlank()));
        verifyNoInteractions(types);
    }

    @Test
    void postRejectsUnreadableFileBeforeSavingAnything() throws Exception {
        mvc.perform(multipart("/catalog").file("file", new byte[]{1, 2, 3}))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(products, brands, categories, types);
    }

    private MockMultipartFile catalogFile(String numericFormat, String... additionalArticles) throws IOException {
        try (XSSFWorkbook workbook = new XSSFWorkbook(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            var sheet = workbook.createSheet();
            Row header = sheet.createRow(0);
            List<String> columns = List.of("Артикул товара", "Наименование товара", "Описание товара", "Категория",
                    "Тип", "Бренд", "Коллекция", "Материалы (через запятую)", "Страна", "Объем", "Цена", "В наличии");
            for (int i = 0; i < columns.size(); i++) {
                header.createCell(i).setCellValue(columns.get(i));
            }
            Row first = sheet.createRow(1);
            first.createCell(0).setCellValue(2817041);
            var style = workbook.createCellStyle();
            style.setDataFormat(workbook.createDataFormat().getFormat(numericFormat));
            first.getCell(0).setCellStyle(style);
            first.createCell(1).setCellValue("Блюдо");
            first.createCell(3).setCellValue("Сервировка");
            first.createCell(4).setCellValue("Блюда");
            first.createCell(5).setCellValue("Bernardaud");
            first.createCell(11).setCellValue("+");
            Row last = sheet.createRow(1824);
            last.createCell(0).setCellValue("001,234");
            last.createCell(1).setCellValue("Чаша");
            last.createCell(3).setCellValue("Сервировка");
            last.createCell(5).setCellValue("Bernardaud");
            for (int i = 0; i < additionalArticles.length; i++) {
                Row row = sheet.createRow(last.getRowNum() + i + 1);
                if (additionalArticles[i] != null) {
                    row.createCell(0).setCellValue(additionalArticles[i]);
                }
                row.createCell(1).setCellValue("Товар " + (i + 1));
                row.createCell(3).setCellValue("Сервировка");
                row.createCell(5).setCellValue("Bernardaud");
            }
            workbook.write(bytes);
            return new MockMultipartFile("file", "catalog.xlsx",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", bytes.toByteArray());
        }
    }
}
