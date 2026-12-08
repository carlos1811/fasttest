package com.example.pets;

import com.example.pets.model.Pet;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

public class PetRepository {
    private final Map<Long, Pet> store = new HashMap<>();

    public Pet save(Pet pet) {
        store.put(pet.getId(), pet);
        return pet;
    }

    public Optional<Pet> findById(long id) {
        return Optional.ofNullable(store.get(id));
    }
}
