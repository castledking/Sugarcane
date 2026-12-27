package io.papermc.paper.sugarcane.sugartab;

import com.mojang.brigadier.Message;
import com.mojang.brigadier.context.StringRange;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.util.function.Consumer;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.ComponentUtils;
import org.jspecify.annotations.Nullable;

/** What this server says to SugarTab, byte by byte. SugarTab's docs/protocol.md describes all of it. */
final class Messages {
    static final int HELLO = 1, REQUEST = 2, STOP = 3;
    private static final int WELCOME = 1, TREE = 2, ANSWER = 3;
    /** Clients before 1.8 cannot read more than 32,767. */
    private static final int MOST_BYTES = 30_000;
    private static final int LONGEST_EXPLANATION = 256;

    private Messages() {
    }

    private static byte[] message(final int type, final Consumer<FriendlyByteBuf> content) {
        final FriendlyByteBuf out = new FriendlyByteBuf(Unpooled.buffer(64));
        out.writeVarInt(type);
        content.accept(out);
        return ByteBufUtil.getBytes(out);
    }

    static byte[] welcome(final int version, final int requestsPerSecond, final int longestText) {
        return message(WELCOME, out -> out.writeVarInt(version).writeVarInt(requestsPerSecond).writeVarInt(longestText));
    }

    static byte[] tree(final long id, final int part, final int parts, final byte[] bytes) {
        return message(TREE, out -> {
            out.writeLong(id);
            out.writeVarInt(part).writeVarInt(parts).writeBytes(bytes);
        });
    }

    static byte[] answer(final int id, final Suggestions suggestions, final Reading reading) {
        final FriendlyByteBuf rest = new FriendlyByteBuf(Unpooled.buffer(64));
        rest.writeVarInt(reading.spans().size());
        for (final Reading.Span span : reading.spans()) {
            rest.writeVarInt(span.start()).writeVarInt(span.length()).writeVarInt(span.argument() ? 1 : 0);
        }
        rest.writeVarInt(reading.errorAt() + 1).writeUtf(explanation(reading.error()));

        final FriendlyByteBuf list = new FriendlyByteBuf(Unpooled.buffer(256));
        int count = 0;
        for (final Suggestion suggestion : suggestions.getList()) {
            if (suggestion.getText().length() > MOST_BYTES / 3 || !reading.mayBeSuggested(suggestion.getText())) continue;
            final int before = list.writerIndex();
            list.writeUtf(suggestion.getText()).writeUtf(explanation(suggestion.getTooltip()));
            if (list.readableBytes() + rest.readableBytes() > MOST_BYTES - 32) {
                list.writerIndex(before);
                break;
            }
            count++;
        }
        final int suggested = count;
        // Where nothing is suggested would tell that something was left out
        final StringRange range = suggested == 0 ? StringRange.at(0) : suggestions.getRange();
        return message(ANSWER, out -> out.writeVarInt(id).writeVarInt(range.getStart()).writeVarInt(range.getEnd())
            .writeVarInt(suggested).writeBytes(list).writeBytes(rest));
    }

    /** One line of plain text. */
    static String explanation(final @Nullable Message message) {
        return message == null ? "" : explanation(ComponentUtils.fromMessage(message).getString());
    }

    static String explanation(final String text) {
        final String line = org.bukkit.ChatColor.stripColor(text.strip().lines().findFirst().orElse(""));
        return line.length() <= LONGEST_EXPLANATION ? line : line.substring(0, LONGEST_EXPLANATION - 1) + "…";
    }
}
