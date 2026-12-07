package com.meme.vwallet.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChangePinRequest {

    @NotBlank(message = "MÃ£ PIN hiá»‡n táº¡i khÃ´ng Ä‘Æ°á»£c Ä‘á»ƒ trá»‘ng")
    @Pattern(regexp = "^[0-9]{6}$", message = "MÃ£ PIN hiá»‡n táº¡i pháº£i gá»“m Ä‘Ãºng 6 chá»¯ sá»‘")
    private String currentPin;

    @NotBlank(message = "MÃ£ PIN má»›i khÃ´ng Ä‘Æ°á»£c Ä‘á»ƒ trá»‘ng")
    @Pattern(regexp = "^[0-9]{6}$", message = "MÃ£ PIN má»›i pháº£i gá»“m Ä‘Ãºng 6 chá»¯ sá»‘")
    private String newPin;

    @NotBlank(message = "XÃ¡c nháº­n mÃ£ PIN má»›i khÃ´ng Ä‘Æ°á»£c Ä‘á»ƒ trá»‘ng")
    @Pattern(regexp = "^[0-9]{6}$", message = "XÃ¡c nháº­n mÃ£ PIN má»›i pháº£i gá»“m Ä‘Ãºng 6 chá»¯ sá»‘")
    private String confirmNewPin;
}
