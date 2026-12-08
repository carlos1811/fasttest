package com.example.people;

import lombok.Builder;
import lombok.Value;

@Value
@Builder
public class PersonDto {
    String fullName;
    int age;
}
