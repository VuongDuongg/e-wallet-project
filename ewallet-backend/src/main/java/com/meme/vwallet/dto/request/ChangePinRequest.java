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

    @NotBlank(message = "Mã PIN hiện tại không được để trống")
    @Pattern(regexp = "^[0-9]{6}$", message = "Mã PIN hiện tại phải gồm đúng 6 chữ số")
    private String currentPin;

    @NotBlank(message = "Mã PIN mới không được để trống")
    @Pattern(regexp = "^[0-9]{6}$", message = "Mã PIN mới phải gồm đúng 6 chữ số")
    private String newPin;

    @NotBlank(message = "Xác nhận mã PIN mới không được để trống")
    @Pattern(regexp = "^[0-9]{6}$", message = "Xác nhận mã PIN mới phải gồm đúng 6 chữ số")
    private String confirmNewPin;
}
