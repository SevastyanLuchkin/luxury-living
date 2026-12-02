package ru.luxury.living.controller;

import com.poiji.bind.Poiji;
import com.poiji.option.PoijiOptions;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.NumberToTextConverter;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import ru.luxury.living.model.Brand;
import ru.luxury.living.model.CatalogExcel;
import ru.luxury.living.model.Category;
import ru.luxury.living.model.Product;
import ru.luxury.living.model.Type;
import ru.luxury.living.repository.BrandRepository;
import ru.luxury.living.repository.CategoryRepository;
import ru.luxury.living.repository.ProductRepository;
import ru.luxury.living.repository.TypeRepository;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

@RestController
@RequestMapping("catalog")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Операции с каталогом")
public class CatalogController {

    private final BrandRepository brandRepository;
    private final CategoryRepository categoryRepository;
    private final TypeRepository typeRepository;
    private final ProductRepository productRepository;

    @PutMapping
    @Transactional
    public int upload(@RequestParam("file") MultipartFile file, @RequestParam(defaultValue = "0") int line) {
        if (line < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "line должен быть неотрицательным");
        }
        return importCatalog(file, line);
    }

    @PostMapping
    @Transactional
    public void parse(@RequestParam("file") MultipartFile file) {
        importCatalog(file, 0);
    }

    private int importCatalog(MultipartFile file, int skippedRows) {
        List<CatalogExcel> catalog = readCatalog(file, skippedRows);
        if (catalog.stream().anyMatch(row -> StringUtils.hasText(row.getArticle()))) {
            productRepository.lockCatalogImport();
        }
        int imported = 0;
        for (CatalogExcel row : catalog) {
            if (StringUtils.hasText(row.getArticle()) && productRepository.existsByCatalogArticle(row.getArticle())) {
                continue;
            }
            Category category = categoryRepository.findByTitleIgnoreCase(row.getCategory())
                    .orElseGet(() -> categoryRepository.save(new Category().setTitle(row.getCategory())));
            Brand brand = brandRepository.findByTitleIgnoreCase(row.getBrand())
                    .orElseGet(() -> brandRepository.save(new Brand().setTitle(row.getBrand())));
            brand.getCategory().add(category);

            Type type = null;
            if (StringUtils.hasText(row.getType())) {
                type = typeRepository.findByTitleIgnoreCase(row.getType())
                        .orElseGet(() -> typeRepository.save(new Type().setTitle(row.getType())));
            }
            productRepository.save(new Product()
                    .setArticle(row.getArticle())
                    .setTitle(row.getName())
                    .setDescription(row.getDescription())
                    .setType(type)
                    .setCategories(Set.of(category))
                    .setBrand(brand)
                    .setMaterials(row.getMaterials())
                    .setCountry(row.getCountry())
                    .setVolume(row.getVolume())
                    .setPrice(getPrice(row))
                    .setCollectionTitle(row.getCollection())
                    .setInStock("+".equals(row.getInStock())));
            imported++;
        }
        log.info("Импортировано товаров: {}, пропущено по артикулу: {}", imported, catalog.size() - imported);
        return imported;
    }

    private List<CatalogExcel> readCatalog(MultipartFile file, int skippedRows) {
        try (InputStream input = file.getInputStream(); XSSFWorkbook workbook = new XSSFWorkbook(input)) {
            Sheet sheet = workbook.getSheetAt(0);
            var options = PoijiOptions.PoijiOptionsBuilder.settings();
            if (skippedRows > 0) {
                options.skip(skippedRows);
            }
            List<CatalogExcel> catalog = Poiji.fromExcel(sheet, CatalogExcel.class, options.build());
            for (CatalogExcel row : catalog) {
                Cell article = sheet.getRow(row.getRowIndex()).getCell(0);
                if (article != null && article.getCellType() == CellType.NUMERIC) {
                    row.setArticle(NumberToTextConverter.toText(article.getNumericCellValue()));
                }
            }
            return catalog;
        } catch (IOException | RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Не удалось прочитать Excel-файл каталога", e);
        }
    }

    @PostMapping("collections")
    @Transactional
    public void addCollections(@RequestParam("file") MultipartFile file) throws IOException {
        try (InputStream is = file.getInputStream()) {
            XSSFWorkbook wb = new XSSFWorkbook(is);

            List<CatalogExcel> catalog =
                    Poiji.fromExcel(wb.getSheetAt(0), CatalogExcel.class)
                            .stream().toList();


            AtomicInteger updated = new AtomicInteger();
            AtomicInteger empty = new AtomicInteger();
            AtomicInteger multiply = new AtomicInteger();
            catalog.forEach(ce -> {
                List<Product> products = productRepository.findByTitleIgnoreCaseAndAndDescriptionIgnoreCase(ce.getName(), ce.getDescription());
                if (products.size() == 1) {
                    Product product = products.get(0).setCollectionTitle(ce.getCollection());
                    productRepository.save(product);
                    updated.getAndIncrement();
                    log.info("product updated {}", product);
                } else if (products.size() == 0) {
                    empty.getAndIncrement();
                    log.info("empty products {} {} {}", ce.getName(), ce.getDescription(), products);
                } else {
                    multiply.getAndIncrement();
                    log.info("multiply products {} {} {}", ce.getName(), ce.getDescription(), products);
                }
            });
            log.info("updated empty multiply {} {} {}", updated.get(), empty.get(), multiply.get());
        }
    }

    private long getPrice(CatalogExcel row) {
        try {
            return Long.parseLong(row.getPrice());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
