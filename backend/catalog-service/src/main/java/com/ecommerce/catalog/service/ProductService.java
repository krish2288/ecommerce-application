package com.ecommerce.catalog.service;

import com.ecommerce.catalog.dto.CategoryDTO;
import com.ecommerce.catalog.dto.ProductDTO;
import com.ecommerce.catalog.entity.Category;
import com.ecommerce.catalog.entity.Product;
import com.ecommerce.catalog.exception.DuplicateResourceException;
import com.ecommerce.catalog.exception.InvalidRequestException;
import com.ecommerce.catalog.exception.ResourceNotFoundException;
import com.ecommerce.catalog.repository.CategoryRepository;
import com.ecommerce.catalog.repository.ProductRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Core catalog domain service managing products, categories, search, and filtering.
 */
@Service
@Transactional(readOnly = true)
public class ProductService {

    private static final Logger logger = LoggerFactory.getLogger(ProductService.class);
    private static final int MAX_PAGE_SIZE = 100;
    private static final Set<String> ALLOWED_SORT_FIELDS = Set.of(
            "id", "name", "price", "finalPrice", "rating", "createdAt", "updatedAt");

    private final ProductRepository productRepository;
    private final CategoryRepository categoryRepository;

    public ProductService(ProductRepository productRepository, CategoryRepository categoryRepository) {
        this.productRepository = productRepository;
        this.categoryRepository = categoryRepository;
    }

    public Page<ProductDTO> getAllProducts(int page, int size, String sortBy, String sortDir) {
        Pageable pageable = buildSortedPageable(page, size, sortBy, sortDir);
        // Paginate at the database level so large catalogs never load fully into JVM memory.
        Page<Product> productPage = productRepository.findByStatus(Product.ProductStatus.ACTIVE, pageable);
        return mapPageToDTO(productPage);
    }

    public ProductDTO getProductById(Long id) {
        Product product = productRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found with id: " + id));
        String categoryName = categoryRepository.findById(product.getCategoryId())
                .map(Category::getName)
                .orElse(null);
        return mapToDTO(product, categoryName);
    }

    public Page<ProductDTO> searchProducts(String keyword, int page, int size) {
        if (keyword == null || keyword.trim().isEmpty()) {
            throw new InvalidRequestException("Search keyword must not be blank", "INVALID_SEARCH_KEYWORD");
        }
        Pageable pageable = buildPageable(page, size);
        return mapPageToDTO(productRepository.searchProducts(keyword.trim(), pageable));
    }

    public Page<ProductDTO> getProductsByCategory(Long categoryId, int page, int size) {
        if (!categoryRepository.existsById(categoryId)) {
            throw new ResourceNotFoundException("Category not found with id: " + categoryId);
        }
        Pageable pageable = buildPageable(page, size);
        return mapPageToDTO(
                productRepository.findByCategoryIdAndStatus(categoryId, Product.ProductStatus.ACTIVE, pageable));
    }

    public Page<ProductDTO> getFilteredProducts(
            Long categoryId,
            String brand,
            BigDecimal minPrice,
            BigDecimal maxPrice,
            int page,
            int size,
            String sortBy,
            String sortDir) {

        validatePriceRange(minPrice, maxPrice);
        String normalizedBrand = (brand != null && !brand.trim().isEmpty()) ? brand.trim() : null;
        Pageable pageable = buildSortedPageable(page, size, sortBy, sortDir);

        return mapPageToDTO(
                productRepository.findFilteredProducts(categoryId, normalizedBrand, minPrice, maxPrice, pageable));
    }

    public List<ProductDTO> getTopRatedProducts(int limit) {
        if (limit < 1 || limit > MAX_PAGE_SIZE) {
            throw new InvalidRequestException(
                    "Limit must be between 1 and " + MAX_PAGE_SIZE, "INVALID_PAGINATION");
        }
        Pageable pageable = PageRequest.of(0, limit);
        return mapListToDTO(productRepository.findTopRatedProducts(pageable));
    }

    @Transactional
    public ProductDTO createProduct(ProductDTO.CreateRequest request) {
        String normalizedSku = request.getSku().trim();
        if (productRepository.existsBySku(normalizedSku)) {
            throw new DuplicateResourceException("Product with SKU already exists", "DUPLICATE_SKU");
        }

        Category category = requireActiveCategory(request.getCategoryId());

        Product product = new Product();
        product.setSku(normalizedSku);
        product.setName(request.getName().trim());
        product.setDescription(request.getDescription());
        product.setCategoryId(category.getId());
        product.setBrand(trimToNull(request.getBrand()));
        product.setPrice(request.getPrice());
        product.setDiscountPercentage(request.getDiscountPercentage() != null
                ? request.getDiscountPercentage() : BigDecimal.ZERO);
        product.setImageUrl(trimToNull(request.getImageUrl()));
        product.setStatus(Product.ProductStatus.ACTIVE);
        product.calculateFinalPrice();

        product = productRepository.save(product);
        logger.info("Product created: id={}, sku={}", product.getId(), product.getSku());
        return mapToDTO(product, category.getName());
    }

    @Transactional
    public ProductDTO updateProduct(Long id, ProductDTO.UpdateRequest request) {
        Product product = productRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found with id: " + id));

        Category targetCategory = null;
        if (request.getCategoryId() != null) {
            targetCategory = requireActiveCategory(request.getCategoryId());
            product.setCategoryId(targetCategory.getId());
        }

        if (request.getName() != null) {
            String trimmedName = request.getName().trim();
            if (trimmedName.isEmpty()) {
                throw new InvalidRequestException("Product name must not be blank", "INVALID_PRODUCT_NAME");
            }
            product.setName(trimmedName);
        }
        if (request.getDescription() != null) {
            product.setDescription(request.getDescription());
        }
        if (request.getBrand() != null) {
            product.setBrand(trimToNull(request.getBrand()));
        }
        if (request.getPrice() != null) {
            product.setPrice(request.getPrice());
        }
        if (request.getDiscountPercentage() != null) {
            product.setDiscountPercentage(request.getDiscountPercentage());
        }
        if (request.getImageUrl() != null) {
            product.setImageUrl(trimToNull(request.getImageUrl()));
        }
        if (request.getStatus() != null) {
            product.setStatus(parseProductStatus(request.getStatus()));
        }

        product.calculateFinalPrice();
        product = productRepository.save(product);
        logger.info("Product updated: id={}", product.getId());

        String categoryName = targetCategory != null
                ? targetCategory.getName()
                : categoryRepository.findById(product.getCategoryId()).map(Category::getName).orElse(null);
        return mapToDTO(product, categoryName);
    }

    @Transactional
    public void deleteProduct(Long id) {
        Product product = productRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found with id: " + id));
        // Soft-deactivate products so historical order items retain valid catalog references.
        product.setStatus(Product.ProductStatus.INACTIVE);
        productRepository.save(product);
        logger.info("Product deactivated: id={}", product.getId());
    }

    public List<CategoryDTO> getAllCategories() {
        return categoryRepository.findByStatus(Category.CategoryStatus.ACTIVE)
                .stream().map(this::mapCategoryToDTO).toList();
    }

    public CategoryDTO getCategoryById(Long id) {
        Category category = categoryRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Category not found with id: " + id));
        return mapCategoryToDTO(category);
    }

    @Transactional
    public CategoryDTO createCategory(CategoryDTO.CreateRequest request) {
        String normalizedName = request.getName().trim();
        if (categoryRepository.existsByNameIgnoreCase(normalizedName)) {
            throw new DuplicateResourceException("Category with this name already exists", "DUPLICATE_CATEGORY");
        }
        Category category = new Category(normalizedName, trimToNull(request.getDescription()));
        category = categoryRepository.save(category);
        logger.info("Category created: id={}", category.getId());
        return mapCategoryToDTO(category);
    }

    @Transactional
    public CategoryDTO updateCategory(Long id, CategoryDTO.CreateRequest request) {
        Category category = categoryRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Category not found with id: " + id));
        String normalizedName = request.getName().trim();
        if (categoryRepository.existsByNameIgnoreCaseAndIdNot(normalizedName, id)) {
            throw new DuplicateResourceException("Category with this name already exists", "DUPLICATE_CATEGORY");
        }
        category.setName(normalizedName);
        if (request.getDescription() != null) {
            category.setDescription(trimToNull(request.getDescription()));
        }
        category = categoryRepository.save(category);
        return mapCategoryToDTO(category);
    }

    @Transactional
    public void deleteCategory(Long id) {
        Category category = categoryRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Category not found with id: " + id));
        if (productRepository.existsByCategoryIdAndStatus(id, Product.ProductStatus.ACTIVE)) {
            throw new InvalidRequestException(
                    "Cannot deactivate category while active products still reference it",
                    "CATEGORY_IN_USE");
        }
        category.setStatus(Category.CategoryStatus.INACTIVE);
        categoryRepository.save(category);
    }

    private Category requireActiveCategory(Long categoryId) {
        Category category = categoryRepository.findById(categoryId)
                .orElseThrow(() -> new ResourceNotFoundException("Category not found with id: " + categoryId));
        if (category.getStatus() != Category.CategoryStatus.ACTIVE) {
            throw new InvalidRequestException("Category is not active: " + categoryId, "INACTIVE_CATEGORY");
        }
        return category;
    }

    private Product.ProductStatus parseProductStatus(String status) {
        try {
            return Product.ProductStatus.valueOf(status.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new InvalidRequestException("Invalid product status: " + status, "INVALID_PRODUCT_STATUS");
        }
    }

    private Pageable buildPageable(int page, int size) {
        if (page < 0) {
            throw new InvalidRequestException("Page index must not be negative", "INVALID_PAGINATION");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new InvalidRequestException(
                    "Page size must be between 1 and " + MAX_PAGE_SIZE, "INVALID_PAGINATION");
        }
        return PageRequest.of(page, size);
    }

    private Pageable buildSortedPageable(int page, int size, String sortBy, String sortDir) {
        if (page < 0) {
            throw new InvalidRequestException("Page index must not be negative", "INVALID_PAGINATION");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new InvalidRequestException(
                    "Page size must be between 1 and " + MAX_PAGE_SIZE, "INVALID_PAGINATION");
        }
        if (sortBy == null || !ALLOWED_SORT_FIELDS.contains(sortBy)) {
            throw new InvalidRequestException("Unsupported sort field: " + sortBy, "INVALID_SORT_FIELD");
        }
        Sort.Direction direction;
        if ("desc".equalsIgnoreCase(sortDir)) {
            direction = Sort.Direction.DESC;
        } else if ("asc".equalsIgnoreCase(sortDir)) {
            direction = Sort.Direction.ASC;
        } else {
            throw new InvalidRequestException("Sort direction must be 'asc' or 'desc'", "INVALID_SORT_DIRECTION");
        }
        return PageRequest.of(page, size, Sort.by(direction, sortBy));
    }

    private void validatePriceRange(BigDecimal minPrice, BigDecimal maxPrice) {
        if (minPrice != null && minPrice.compareTo(BigDecimal.ZERO) < 0) {
            throw new InvalidRequestException("Minimum price cannot be negative", "INVALID_PRICE_RANGE");
        }
        if (maxPrice != null && maxPrice.compareTo(BigDecimal.ZERO) < 0) {
            throw new InvalidRequestException("Maximum price cannot be negative", "INVALID_PRICE_RANGE");
        }
        if (minPrice != null && maxPrice != null && minPrice.compareTo(maxPrice) > 0) {
            throw new InvalidRequestException(
                    "Minimum price cannot exceed maximum price", "INVALID_PRICE_RANGE");
        }
    }

    private Page<ProductDTO> mapPageToDTO(Page<Product> productPage) {
        Map<Long, String> categoryNames = loadCategoryNames(productPage.getContent());
        return productPage.map(product -> mapToDTO(product, categoryNames.get(product.getCategoryId())));
    }

    private List<ProductDTO> mapListToDTO(List<Product> products) {
        Map<Long, String> categoryNames = loadCategoryNames(products);
        return products.stream()
                .map(product -> mapToDTO(product, categoryNames.get(product.getCategoryId())))
                .toList();
    }

    /**
     * Batch-loads category names for a page/list of products in a single query to avoid N+1 lookups.
     */
    private Map<Long, String> loadCategoryNames(List<Product> products) {
        Set<Long> categoryIds = products.stream()
                .map(Product::getCategoryId)
                .collect(Collectors.toSet());
        if (categoryIds.isEmpty()) {
            return Map.of();
        }
        return categoryRepository.findAllById(categoryIds).stream()
                .collect(Collectors.toMap(Category::getId, Category::getName));
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private ProductDTO mapToDTO(Product product, String categoryName) {
        ProductDTO dto = new ProductDTO();
        dto.setId(product.getId());
        dto.setSku(product.getSku());
        dto.setName(product.getName());
        dto.setDescription(product.getDescription());
        dto.setCategoryId(product.getCategoryId());
        dto.setCategoryName(categoryName);
        dto.setBrand(product.getBrand());
        dto.setPrice(product.getPrice());
        dto.setDiscountPercentage(product.getDiscountPercentage());
        dto.setFinalPrice(product.getFinalPrice());
        dto.setImageUrl(product.getImageUrl());
        dto.setRating(product.getRating());
        dto.setStatus(product.getStatus().name());
        dto.setCreatedAt(product.getCreatedAt());
        return dto;
    }

    private CategoryDTO mapCategoryToDTO(Category category) {
        CategoryDTO dto = new CategoryDTO();
        dto.setId(category.getId());
        dto.setName(category.getName());
        dto.setDescription(category.getDescription());
        dto.setStatus(category.getStatus().name());
        dto.setCreatedAt(category.getCreatedAt());
        return dto;
    }
}
