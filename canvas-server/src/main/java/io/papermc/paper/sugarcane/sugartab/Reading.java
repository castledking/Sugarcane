package io.papermc.paper.sugarcane.sugartab;

import com.mojang.brigadier.Message;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.context.CommandContextBuilder;
import com.mojang.brigadier.context.ParsedCommandNode;
import com.mojang.brigadier.context.StringRange;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import io.papermc.paper.sugarcane.sugartab.CommandTree.Names;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/**
 * How the server understood the start of a command, as far as the player may know. The server checks permissions, but a
 * command that a plugin only hides from the player's list is still there. Here it looks like one that does not exist.
 *
 * @param errorAt where it stops making sense, or -1
 * @param error why, or null
 * @param allowed filters even replacements supplied by a send-suggestions event
 */
record Reading(List<Span> spans, int errorAt, @Nullable Message error, Predicate<String> allowed) {
    static final Reading NOTHING = new Reading(List.of(), -1, null, _ -> false);

    record Span(int start, int length, boolean argument) {
    }

    static Reading unknown() {
        return new Reading(List.of(), 1, unknown(List.of()), _ -> false);
    }

    /** Resolve on the player's region. Never invoke a provider on a hidden branch, even when the parent is visible. */
    record Result(Reading reading, CompletableFuture<Suggestions> suggestions) {
    }

    static <S> Result of(final CommandTree tree, final ParseResults<S> results, final Predicate<String> isPlugins, final @Nullable Suggestions override) {
        final String text = results.getReader().getString();
        final int cursor = text.length();
        final List<Span> spans = new ArrayList<>();
        Names at = tree.root, visible = at;
        boolean plugins = false, pluginParent = false;
        for (CommandContextBuilder<S> context = results.getContext(); context != null; context = context.getChild()) {
            for (final ParsedCommandNode<S> parsed : context.getNodes()) {
                final CommandNode<S> node = parsed.getNode();
                final StringRange range = parsed.getRange();
                final boolean argument = node instanceof ArgumentCommandNode<?, ?>;
                Names next = at.next().get(node.getName());
                if (next == null && argument && plugins) next = Names.NONE;
                if (next == null) {
                    // while it is being typed, it may still become something else
                    return resolve(results, spans, range.getStart(), unknown(spans), range.getEnd() < cursor ? null : visible, pluginParent, override);
                }
                if (at.next() == tree.root.next()) plugins = !argument && isPlugins.test(node.getName());
                spans.add(new Span(range.getStart(), range.getLength(), argument));
                at = next;
                if (range.getEnd() < cursor) {
                    visible = at;
                    pluginParent = plugins;
                }
            }
        }

        final int stop = results.getReader().getCursor(), errorAt = stop < cursor && text.charAt(stop) == ' ' ? stop + 1 : stop;
        return resolve(results, spans, errorAt >= cursor ? -1 : errorAt, errorAt >= cursor ? null : error(results, spans, at), visible, pluginParent, override);
    }

    private static <S> Result resolve(
        final ParseResults<S> results, final List<Span> spans, final int errorAt, final @Nullable Message error,
        final @Nullable Names visible, final boolean plugin, final @Nullable Suggestions override
    ) {
        if (visible == null) return new Result(new Reading(spans, errorAt, error, _ -> false), Suggestions.empty());
        final String text = results.getReader().getString();
        final var context = results.getContext().build(text);
        final var site = results.getContext().findSuggestionContext(text.length());
        final List<CompletableFuture<Suggestions>> pending = new ArrayList<>();
        final Set<String> literals = new HashSet<>(), hidden = new HashSet<>();
        boolean dynamic = false;
        // Registration can replace root entries. Take the snapshot before calling any plugin.
        final List<CommandNode<S>> children;
        synchronized (site.parent) {
            children = List.copyOf(site.parent.getChildren());
        }
        for (final CommandNode<S> child : children) {
            final boolean argument = child instanceof ArgumentCommandNode<?, ?>;
            // Bukkit represents the entire tail with one greedy argument, even with a custom client tree.
            final boolean bukkit = plugin && argument && child.getName().equals("args");
            if ((!bukkit && !visible.next().containsKey(child.getName())) || !child.canUse(context.getSource())) {
                if (!argument) hidden.add(child.getName());
                continue;
            }
            if (argument) dynamic = true;
            else literals.add(child.getName());
            if (override != null) continue;
            try {
                pending.add(child.listSuggestions(context, new SuggestionsBuilder(text, Math.min(site.startPos, text.length()))));
            } catch (final CommandSyntaxException ignored) {
                // As in Brigadier, other branches can still supply suggestions.
            }
        }
        final boolean values = dynamic;
        final Reading reading = new Reading(spans, errorAt, error, name -> literals.contains(name) || (values && !hidden.contains(name)));
        if (override != null) return new Result(reading, CompletableFuture.completedFuture(override));
        return new Result(reading, CompletableFuture.allOf(pending.toArray(CompletableFuture[]::new))
            .thenApply(_ -> Suggestions.merge(text, pending.stream().map(CompletableFuture::join).toList())));
    }

    private static <S> Message error(final ParseResults<S> results, final List<Span> spans, final Names at) {
        CommandSyntaxException only = null;
        for (final Map.Entry<CommandNode<S>, CommandSyntaxException> tried : results.getExceptions().entrySet()) {
            if (!at.next().containsKey(tried.getKey().getName())) continue;
            if (only != null) return unknown(spans);
            only = tried.getValue();
        }
        return only == null ? unknown(spans) : only.getRawMessage();
    }

    private static Message unknown(final List<Span> spans) {
        return message(spans.isEmpty() ? CommandSyntaxException.BUILT_IN_EXCEPTIONS.dispatcherUnknownCommand() : CommandSyntaxException.BUILT_IN_EXCEPTIONS.dispatcherUnknownArgument());
    }

    private static Message message(final SimpleCommandExceptionType type) {
        return type.create().getRawMessage();
    }

    boolean mayBeSuggested(final String suggestion) {
        return this.allowed.test(suggestion);
    }
}
