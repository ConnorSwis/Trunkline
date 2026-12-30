package dev.trunkline.mod.fax;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.trunkline.core.fax.FaxDocument;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;

/** What is printed on one {@code trunkline:fax_page}. */
public record FaxPage(String from, boolean verified, long at, int page, int pages, String title, String text) {
    static final Codec<FaxPage> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.string(0, 128).fieldOf("from").forGetter(FaxPage::from),
            Codec.BOOL.fieldOf("verified").forGetter(FaxPage::verified),
            Codec.LONG.fieldOf("at").forGetter(FaxPage::at),
            Codec.intRange(1, FaxDocument.MAX_PAGES).fieldOf("page").forGetter(FaxPage::page),
            Codec.intRange(1, FaxDocument.MAX_PAGES).fieldOf("pages").forGetter(FaxPage::pages),
            Codec.string(0, FaxDocument.MAX_TITLE).fieldOf("title").forGetter(FaxPage::title),
            Codec.string(0, FaxDocument.MAX_PAGE_BYTES).fieldOf("text").forGetter(FaxPage::text))
            .apply(instance, FaxPage::new));

    static final StreamCodec<FriendlyByteBuf, FaxPage> STREAM_CODEC = StreamCodec.of((buf, page) -> {
        buf.writeUtf(page.from, 128);
        buf.writeBoolean(page.verified);
        buf.writeLong(page.at);
        buf.writeVarInt(page.page);
        buf.writeVarInt(page.pages);
        buf.writeUtf(page.title, FaxDocument.MAX_TITLE);
        buf.writeUtf(page.text, FaxDocument.MAX_PAGE_BYTES);
    }, buf -> new FaxPage(buf.readUtf(128), buf.readBoolean(), buf.readLong(), buf.readVarInt(), buf.readVarInt(),
            buf.readUtf(FaxDocument.MAX_TITLE), buf.readUtf(FaxDocument.MAX_PAGE_BYTES)));
}
