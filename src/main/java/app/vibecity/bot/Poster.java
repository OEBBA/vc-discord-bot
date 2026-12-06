package app.vibecity.bot;

import java.util.ArrayList;
import java.util.List;

import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.dv8tion.jda.api.interactions.components.ActionRow;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import net.dv8tion.jda.api.requests.ErrorResponse;
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder;
import net.dv8tion.jda.api.utils.messages.MessageCreateData;
import net.dv8tion.jda.api.utils.messages.MessageEditBuilder;

/**
 * Sends and edits {@link Cards.Card}s. Discord rejects link buttons whose address it doesn't accept (e.g. some local
 * test addresses); then the card is sent again with the links written into the text, so a post is never lost.
 */
public final class Poster {

    private Poster() {}

    public static Message send(TextChannel channel, Cards.Card card) {
        try {
            return channel.sendMessage(create(card, true)).complete();
        } catch (ErrorResponseException e) {
            if (e.getErrorResponse() != ErrorResponse.INVALID_FORM_BODY || card.buttons().isEmpty()) throw e;
            return channel.sendMessage(create(card, false)).complete();
        }
    }

    public static void edit(TextChannel channel, String messageId, Cards.Card card) {
        try {
            channel.editMessageById(messageId, edit(card, true)).complete();
        } catch (ErrorResponseException e) {
            if (e.getErrorResponse() != ErrorResponse.INVALID_FORM_BODY || card.buttons().isEmpty()) throw e;
            channel.editMessageById(messageId, edit(card, false)).complete();
        }
    }

    public static MessageCreateData create(Cards.Card card, boolean buttons) {
        MessageCreateBuilder b = new MessageCreateBuilder().setEmbeds(buttons ? card.embed() : withLinks(card));
        if (card.content() != null) b.setContent(card.content());
        // only the role the card is meant to ping; never @everyone or users named in song titles
        b.setAllowedMentions(List.of());
        if (card.pingRoleId() != null) b.mentionRoles(card.pingRoleId());
        if (buttons && !card.buttons().isEmpty()) b.setComponents(rows(card.buttons()));
        return b.build();
    }

    static net.dv8tion.jda.api.utils.messages.MessageEditData edit(Cards.Card card, boolean buttons) {
        MessageEditBuilder b = new MessageEditBuilder().setEmbeds(buttons ? card.embed() : withLinks(card));
        b.setComponents(buttons && !card.buttons().isEmpty() ? rows(card.buttons()) : List.of());
        return b.build();
    }

    static List<ActionRow> rows(List<Button> buttons) {
        List<ActionRow> rows = new ArrayList<>();
        for (int i = 0; i < buttons.size(); i += 5) rows.add(ActionRow.of(buttons.subList(i, Math.min(i + 5, buttons.size()))));
        return rows;
    }

    /** The embed with "Label: address" lines added, for when Discord won't take the buttons. */
    static MessageEmbed withLinks(Cards.Card card) {
        if (card.buttons().isEmpty()) return card.embed();
        StringBuilder sb = new StringBuilder(card.embed().getDescription() == null ? "" : card.embed().getDescription());
        sb.append("\n");
        for (Button b : card.buttons()) sb.append("\n").append(b.getLabel()).append(": ").append(b.getUrl());
        return new EmbedBuilder(card.embed()).setDescription(sb.toString().strip()).build();
    }
}
