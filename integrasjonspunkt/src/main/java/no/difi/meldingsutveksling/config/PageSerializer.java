package no.difi.meldingsutveksling.config;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ser.std.StdSerializer;

/**
 * Writes {@link Page} responses in the JSON structure the NextMove API has always returned,
 * i.e. what Jackson produced from the getters of {@code PageImpl} (properties sorted alphabetically).
 * <p>
 * Spring Data does not guarantee that structure across versions and warns about it at runtime. Its
 * recommended alternative ({@code PagedModel} via {@code VIA_DTO}) has a different structure and would
 * break API clients, so the structure is written explicitly here instead. Having a dedicated serializer
 * also means Spring Data no longer builds a bean serializer for {@code PageImpl}, which is where the
 * warning is logged.
 * <p>
 * Pageable and Sort are written with the properties of {@code PageRequest}, {@code Pageable.unpaged()} and
 * plain {@code Sort}, which is all the controllers produce. Extra properties of other implementations (e.g.
 * {@code QPageRequest}, {@code JpaSort}) are not written.
 */
class PageSerializer extends StdSerializer<Page<?>> {

    PageSerializer() {
        super(Page.class);
    }

    @Override
    public void serialize(Page<?> page, JsonGenerator gen, SerializationContext ctxt) {
        gen.writeStartObject(page);
        gen.writeName("content");
        ctxt.writeValue(gen, page.getContent());
        gen.writeBooleanProperty("empty", page.isEmpty());
        gen.writeBooleanProperty("first", page.isFirst());
        gen.writeBooleanProperty("last", page.isLast());
        gen.writeNumberProperty("number", page.getNumber());
        gen.writeNumberProperty("numberOfElements", page.getNumberOfElements());
        gen.writeName("pageable");
        writePageable(page.getPageable(), gen);
        gen.writeNumberProperty("size", page.getSize());
        gen.writeName("sort");
        writeSort(page.getSort(), gen);
        gen.writeNumberProperty("totalElements", page.getTotalElements());
        gen.writeNumberProperty("totalPages", page.getTotalPages());
        gen.writeEndObject();
    }

    private static void writePageable(Pageable pageable, JsonGenerator gen) {
        if (pageable.isUnpaged()) {
            // Spring Data has always rendered Pageable.unpaged() as its enum constant name
            gen.writeString("INSTANCE");
            return;
        }
        gen.writeStartObject(pageable);
        gen.writeNumberProperty("offset", pageable.getOffset());
        gen.writeNumberProperty("pageNumber", pageable.getPageNumber());
        gen.writeNumberProperty("pageSize", pageable.getPageSize());
        gen.writeBooleanProperty("paged", pageable.isPaged());
        gen.writeName("sort");
        writeSort(pageable.getSort(), gen);
        gen.writeBooleanProperty("unpaged", pageable.isUnpaged());
        gen.writeEndObject();
    }

    private static void writeSort(Sort sort, JsonGenerator gen) {
        gen.writeStartObject(sort);
        gen.writeBooleanProperty("empty", sort.isEmpty());
        gen.writeBooleanProperty("sorted", sort.isSorted());
        gen.writeBooleanProperty("unsorted", sort.isUnsorted());
        gen.writeEndObject();
    }
}
